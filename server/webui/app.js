"use strict";
const $ = id => document.getElementById(id);
const show = (id, value) => { $(id).hidden = !value; };
let status, mode = "login", user, notes = [], selected = null, dirty = false, busy = false, preview = false;
async function api(path, method = "GET", data) {
  const res = await fetch("/api" + path, {method, credentials:"same-origin", headers:{"X-Lyd-Client":"web", ...(data ? {"Content-Type":"application/json"} : {})}, ...(data ? {body:JSON.stringify(data)} : {})});
  const result = await res.json();
  if (!res.ok) throw Object.assign(new Error(result.error || "Request failed"), {status:res.status});
  return result;
}
function authMode(next) {
  mode = next;
  $("auth-title").textContent = {setup:"Create administrator",login:"Welcome back",register:"Create an account"}[mode];
  $("auth-description").textContent = {setup:"Set up the first account on your notes server.",login:"Sign in to your self-hosted notes.",register:"Create your personal notes workspace."}[mode];
  $("auth-submit").textContent = {setup:"Create administrator",login:"Sign in",register:"Create account"}[mode];
  $("auth-switch").textContent = mode === "login" ? "Create an account" : "Already have an account? Sign in";
  $("password").autocomplete = mode === "login" ? "current-password" : "new-password";
  $("password").minLength = mode === "login" ? 0 : 10;
  show("auth-switch", mode !== "setup" && status.registration_enabled);
  show("auth-form", true);
}
async function boot() {
  show("auth", true); show("workspace", false); show("logout", false); show("retry", false); show("auth-form", false);
  $("identity").textContent = ""; $("auth-message").textContent = "";
  try {
    status = await api("/status");
    if (!status.setup_required) {
      try { await enter((await api("/me")).user); return; }
      catch(e) { if(e.status !== 401) throw e; }
    }
    authMode(status.setup_required ? "setup" : "login");
  } catch(e) {
    $("auth-title").textContent = "Server unavailable"; $("auth-description").textContent = "Check the connection and try again.";
    $("auth-message").textContent = e.message; show("retry", true);
  }
}
async function enter(profile) {
  user = profile; $("identity").textContent = user.username + (user.role === "admin" ? " · Admin" : "");
  show("auth", false); show("workspace", true); show("logout", true);
  select(null, true); await refresh(true);
}
$("retry").onclick = boot;
$("auth-switch").onclick = () => { $("auth-message").textContent = ""; authMode(mode === "login" ? "register" : "login"); };
$("auth-form").onsubmit = async event => {
  event.preventDefault(); $("auth-submit").disabled = true; $("auth-message").textContent = "";
  try {
    const result = await api("/auth/" + mode, "POST", {username:$("username").value.trim(),password:$("password").value});
    $("password").value = ""; await enter(result.user);
  } catch(e) {
    $("auth-message").textContent = e.message;
    if(mode === "setup" && e.status === 409) { try { status = await api("/status"); if(!status.setup_required) authMode("login"); } catch(_) {} }
  } finally { $("auth-submit").disabled = false; }
};
function canLeave() { return !dirty || confirm("Discard unsaved changes?"); }
function setBusy(value) {
  busy = value;
  for (const id of ["new-note","refresh","save","delete","logout","title","body","preview-toggle"]) $(id).disabled = value;
  for(const b of document.querySelectorAll("[data-format]")) b.disabled = value;
}
function select(note, force = false) {
  if (!force && (busy || !canLeave())) return;
  selected = note; dirty = false; preview = false;
  show("empty", !note); show("document", !!note); show("preview", false); show("body", true);
  $("preview-toggle").textContent = "Preview";
  if(note) {
    $("title").value = note.title; $("body").value = note.body;
    $("save-state").textContent = note.id ? "Synced" : "New draft";
    show("delete", !!note.id);
  }
  $("workspace-message").textContent = ""; renderList();
}
function renderList() {
  const list = $("note-list"); list.replaceChildren();
  const q = $("search").value.toLowerCase();
  for(const note of notes.filter(n => (n.title + "\n" + n.body).toLowerCase().includes(q))) {
    const button = document.createElement("button");
    button.classList.toggle("active", selected?.id === note.id);
    const title = document.createElement("strong"); title.textContent = note.title || "Untitled";
    const date = document.createElement("small"); date.textContent = new Date(note.updated_at).toLocaleString();
    button.append(title,date); button.onclick = () => select(note); list.append(button);
  }
}
async function refresh(force = false) {
  if(busy || (!force && !canLeave())) return;
  setBusy(true); $("workspace-message").textContent = "";
  try {
    notes = (await api("/notes")).notes;
    select(selected?.id ? notes.find(n=>n.id === selected.id) || null : null, true);
  } catch(e) { $("workspace-message").textContent = e.message; }
  finally { setBusy(false); }
}
$("refresh").onclick = () => refresh();
$("search").oninput = renderList;
$("new-note").onclick = () => select({id:null,title:"",body:"",version:0});
function markDirty() { dirty = true; $("save-state").textContent = "Unsaved changes"; if(preview) renderPreview(); }
$("title").oninput = $("body").oninput = markDirty;
$("save").onclick = async () => {
  if(!selected || busy) return;
  setBusy(true); $("workspace-message").textContent = "";
  try {
    const data = {title:$("title").value,body:$("body").value,version:selected.version};
    const saved = await api(selected.id ? "/notes/"+selected.id : "/notes",selected.id ? "PUT":"POST",data);
    notes = [saved,...notes.filter(n=>n.id!==saved.id)]; select(saved,true);
  } catch(e) { $("workspace-message").textContent = e.message; }
  finally { setBusy(false); }
};
$("delete").onclick = async () => {
  if(!selected?.id || busy || !confirm("Delete this note permanently?")) return;
  setBusy(true);
  try { await api("/notes/"+selected.id,"DELETE",{version:selected.version}); notes=notes.filter(n=>n.id!==selected.id); select(null,true); }
  catch(e) { $("workspace-message").textContent=e.message; }
  finally { setBusy(false); }
};
$("logout").onclick = async () => {
  if(busy || !canLeave()) return;
  setBusy(true);
  try { await api("/auth/logout","POST",{}); notes=[]; select(null,true); await boot(); }
  catch(e) { if(e.status===401) { notes=[];select(null,true);await boot(); } else $("workspace-message").textContent=e.message; }
  finally { setBusy(false); }
};
const formats = {bold:["**","**"],italic:["_","_"],strike:["~~","~~"],heading:["# ",""],list:["- ",""],number:["1. ",""],task:["- [ ] ",""],quote:["> ",""],code:["`","`"],link:["[","](https://)"]};
function format(key) {
  if(busy || !selected || preview) return;
  const input = $("body"), start=input.selectionStart,end=input.selectionEnd, [before,after]=formats[key];
  const prefix = after === "" && start>0 && input.value[start-1] !== "\n" ? "\n" + before : before;
  input.setRangeText(prefix+input.value.slice(start,end)+after,start,end,"select");
  input.setSelectionRange(start+prefix.length,end+prefix.length); input.focus(); markDirty();
}
for(const button of document.querySelectorAll("[data-format]")) {
  button.onmousedown = event => event.preventDefault();
  button.onclick = () => format(button.dataset.format);
}
$("body").onkeydown = event => {
  if((event.ctrlKey || event.metaKey) && ["b","i"].includes(event.key.toLowerCase())) { event.preventDefault(); format(event.key.toLowerCase()==="b"?"bold":"italic"); }
};
function inline(parent, value) {
  // A deliberately small safe Markdown preview: text is never interpreted as HTML.
  const rex = /(\*\*[^*]+\*\*|~~[^~]+~~|_[^_]+_|`[^`]+`|\[[^\]]+\]\([^)]+\))/g;
  let start=0;
  for(const match of value.matchAll(rex)) {
    parent.append(document.createTextNode(value.slice(start,match.index)));
    const token=match[0]; let tag,content;
    if(token.startsWith("**")) {tag="strong";content=token.slice(2,-2);}
    else if(token.startsWith("~~")) {tag="s";content=token.slice(2,-2);}
    else if(token.startsWith("_")) {tag="em";content=token.slice(1,-1);}
    else if(token.startsWith("`")) {tag="code";content=token.slice(1,-1);}
    else {tag="span";content=token.slice(1,token.indexOf("]"))+" ("+token.slice(token.indexOf("(")+1,-1)+")";}
    const node=document.createElement(tag); node.textContent=content; parent.append(node); start=match.index+token.length;
  }
  parent.append(document.createTextNode(value.slice(start)));
}
function renderPreview() {
  const target=$("preview"); target.replaceChildren();
  let inFence=false;
  for(let line of $("body").value.split("\n")) {
    if(line.startsWith("```")) {inFence=!inFence;continue;}
    let tag="div"; const heading=line.match(/^(#{1,6}) /);
    if(inFence) tag="code";
    else if(heading) {tag="h"+heading[1].length;line=line.slice(heading[0].length);}
    else if(line.startsWith("> ")) {tag="blockquote";line=line.slice(2);}
    else if(line.startsWith("- [ ] ")) line="☐ "+line.slice(6);
    else if(line.startsWith("- [x] ")) line="☑ "+line.slice(6);
    else if(line.startsWith("- ")) line="• "+line.slice(2);
    const element=document.createElement(tag); if(inFence) element.textContent=line+"\n";else inline(element,line); target.append(element);
  }
}
$("preview-toggle").onclick = () => {
  preview=!preview;show("body",!preview);show("preview",preview);
  $("preview-toggle").textContent=preview?"Edit":"Preview";if(preview) renderPreview();
};
window.addEventListener("beforeunload",event=>{if(dirty){event.preventDefault();event.returnValue="";}});
boot();
