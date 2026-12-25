"use strict";
const $ = id => document.getElementById(id);
const show = (id, value) => { $(id).hidden = !value; };
let status, mode = "login", user, notes = [], selected = null, dirty = false, busy = false, preview = false, syncing = false, conflict = false;
async function api(path, method = "GET", data) {
  const controller = new AbortController();
  const timeout = setTimeout(()=>controller.abort(),15000);
  try {
    const res = await fetch("/api" + path, {method, signal:controller.signal, credentials:"same-origin", headers:{"X-Lyd-Client":"web", ...(data ? {"Content-Type":"application/json"} : {})}, ...(data ? {body:JSON.stringify(data)} : {})});
    const result = await res.json();
    if (!res.ok) throw Object.assign(new Error(result.error || "Request failed"), {status:res.status});
    return result;
  } finally { clearTimeout(timeout); }
}
function authMode(next) {
  mode = next;
  $("auth-title").textContent = {setup:"Create administrator",login:"Welcome back",register:"Create an account"}[mode];
  $("auth-description").textContent = {setup:"Set up the first account on your notes server.",login:"Sign in to your self-hosted notes.",register:"Create your personal notes workspace."}[mode];
  $("auth-submit").textContent = {setup:"Create administrator",login:"Sign in",register:"Create account"}[mode];
  $("auth-switch").textContent = mode === "login" ? "Create an account" : "Already have an account? Sign in";
  $("password").autocomplete = mode === "login" ? "current-password" : "new-password";
  $("password").minLength = mode === "login" ? 0 : 8;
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
function canLeave() { if(syncing) return false; return !dirty || confirm("Discard unsaved changes?"); }
function setBusy(value) {
  busy = value;
  for (const id of ["new-note","refresh","save","delete","logout","title","body","preview-toggle","tags","pinned","archived","note-link","photo-upload","lock-note","export-backup","restore-backup"]) $(id).disabled = value;
  for(const b of document.querySelectorAll("[data-format]")) b.disabled = value || selected?.kind === "canvas";
  $("save").disabled = value || conflict;
  for(const id of ["body","preview-toggle","photo-upload","note-link"]) $(id).disabled = value || selected?.kind === "canvas";
}
function select(note, force = false) {
  if (!force && (busy || !canLeave())) return;
  if (selected?.locked && selected.id !== note?.id) api("/notes/"+selected.id+"/relock","POST",{}).catch(()=>{});
  selected = note; dirty = false; preview = false; conflict = false;
  show("save-copy",false); show("reload-conflict",false);
  show("empty", !note); show("document", !!note); show("preview", false); show("body", true);
  $("preview-toggle").textContent = "Preview";
  if(note) {
    $("title").value = note.title; $("body").value = note.body;
    $("tags").value = (note.tags || []).join(", "); $("pinned").checked = !!note.pinned; $("archived").checked = !!note.archived;
    $("save-state").textContent = note.id ? "Synced" : "New draft";
    show("delete", !!note.id);
    show("lock-note", !!note.id);
    $("lock-note").textContent = note.locked ? "Remove password lock" : "Lock note";
    if (note.kind === "canvas") {
      preview = true; show("body", false); show("preview", true);
      $("preview-toggle").textContent = "Canvas (edit on Android)";
      renderPreview();
    }
  } else { $("title").value=""; $("body").value=""; $("preview").replaceChildren(); }
  setBusy(busy);
  $("workspace-message").textContent = ""; renderList();
}
function askPassword(title) {
  return new Promise(resolve => {
    const dialog=$("password-dialog"), input=$("note-password");
    $("password-title").textContent=title; input.value=""; dialog.returnValue="";
    $("password-cancel").onclick=()=>dialog.close("cancel");
    dialog.addEventListener("close",()=>{ const value=dialog.returnValue==="confirm"?input.value:null; input.value=""; resolve(value); },{once:true});
    dialog.showModal(); input.focus();
  });
}
async function openSelected(note) {
  if (busy || !canLeave()) return;
  if (!note.locked) { select(note,true); return; }
  const password = await askPassword("Unlock note");
  if (password===null) return;
  setBusy(true);
  try { select(await api("/notes/"+note.id+"/unlock","POST",{password}),true); }
  catch(e) { $("workspace-message").textContent=e.message; }
  finally { setBusy(false); }
}
$("lock-note").onclick=async()=>{
  if(!selected?.id || busy || syncing || dirty) { $("workspace-message").textContent="Save the note before changing its lock."; return; }
  const password=await askPassword(selected.locked?"Remove note lock":"Lock note");
  if(password===null) return;
  setBusy(true);
  try {
    const note=await api("/notes/"+selected.id+"/lock","POST",{password,version:selected.version,locked:!selected.locked});
    notes=notes.map(n=>n.id===note.id?note:n); select(null,true);
  } catch(e) { $("workspace-message").textContent=e.message; }
  finally { setBusy(false); }
};
function renderList() {
  const list = $("note-list"); list.replaceChildren();
  const q = $("search").value.toLowerCase();
  const selectedTag = $("tag-filter").value;
  $("tag-filter").replaceChildren(new Option("All tags", ""));
  for (const tag of [...new Set(notes.flatMap(n => n.tags || []))].sort()) $("tag-filter").add(new Option(tag,tag));
  $("tag-filter").value = selectedTag;
  if ($("tag-filter").selectedIndex < 0) $("tag-filter").value = "";
  for(const note of notes.filter(n => !!n.archived === $("show-archive").checked &&
      (!$("tag-filter").value || (n.tags || []).includes($("tag-filter").value)) &&
      (n.title + "\n" + n.body).toLowerCase().includes(q)).sort((a,b)=>Number(!!b.pinned)-Number(!!a.pinned)||b.updated_at-a.updated_at)) {
    const button = document.createElement("button");
    button.classList.toggle("active", selected?.id === note.id);
    const title = document.createElement("strong"); title.textContent = (note.locked ? "🔒 " : "") + (note.pinned ? "📌 " : "") + (note.title || "Untitled");
    const date = document.createElement("small"); date.textContent = new Date(note.updated_at).toLocaleString();
    button.append(title,date); button.onclick = () => openSelected(note); list.append(button);
  }
}
async function refresh(force = false) {
  if(busy || (!force && !canLeave())) return;
  setBusy(true); $("workspace-message").textContent = "";
  try {
    notes = (await api("/notes")).notes;
    select(selected?.id && !selected.locked ? notes.find(n=>n.id === selected.id && !n.locked) || null : null, true);
  } catch(e) { $("workspace-message").textContent = e.message; }
  finally { setBusy(false); }
}
$("refresh").onclick = () => refresh();
$("search").oninput = renderList;
$("show-archive").onchange = $("tag-filter").onchange = renderList;
$("export-backup").onclick = async () => {
  try {
    let backup;
    if(notes.some(n=>n.locked)) {
      const password=await askPassword("Confirm password to export private notes");
      if(password===null) return;
      backup=await api("/backup/export","POST",{password});
    } else backup=await api("/backup");
    const url = URL.createObjectURL(new Blob([JSON.stringify(backup)], {type:"application/json"}));
    const link = document.createElement("a"); link.href = url; link.download = "lyd-notes-backup.json";
    link.click(); setTimeout(()=>URL.revokeObjectURL(url), 1000);
  } catch(e) { $("workspace-message").textContent = e.message; }
};
$("restore-backup").onclick = () => { if(canLeave()) $("backup-file").click(); };
$("backup-file").onchange = async () => {
  const file = $("backup-file").files[0]; $("backup-file").value = "";
  if (!file || busy) return;
  if (!confirm("Restore missing notes? Existing notes will not be overwritten.")) return;
  try {
    if (file.size > 32000000) throw new Error("Backup exceeds 32 MB.");
    const result = await api("/backup","POST",JSON.parse(await file.text()));
    await refresh(true);
    $("workspace-message").textContent = `Restored ${result.imported} notes; skipped ${result.skipped} existing notes.`;
  } catch(e) { $("workspace-message").textContent = e.message; }
};
$("new-note").onclick = () => select({id:null,title:"",body:"",version:0});
function markDirty() { dirty = true; $("save-state").textContent = "Unsaved changes"; if(preview) renderPreview(); }
$("title").oninput = $("body").oninput = $("tags").oninput = markDirty;
$("pinned").onchange = $("archived").onchange = markDirty;
$("save").onclick = async () => {
  if(!selected || busy || syncing || conflict) return;
  setBusy(true); $("workspace-message").textContent = "";
  try {
    const data = {title:$("title").value,body:$("body").value,version:selected.version,kind:selected.kind||"text",archived:$("archived").checked,pinned:$("pinned").checked,tags:$("tags").value.split(",").map(t=>t.trim()).filter(Boolean)};
    const saved = await api(selected.id ? "/notes/"+selected.id : "/notes",selected.id ? "PUT":"POST",data);
    notes = [saved.locked?{...saved,body:""}:saved,...notes.filter(n=>n.id!==saved.id)]; select(saved,true);
  } catch(e) { $("workspace-message").textContent = e.message; }
  finally { setBusy(false); }
};
$("delete").onclick = async () => {
  if(!selected?.id || busy || syncing || !confirm("Delete this note permanently?")) return;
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
  if (key === "codeblock") {
    const input = $("body"), start = input.selectionStart, end = input.selectionEnd;
    const code = input.value.slice(start,end);
    const fence = "`".repeat(Math.max(3, ...Array.from(code.matchAll(/`+/g), m=>m[0].length+1)));
    const prefix = start>0 && input.value[start-1]!=="\n" ? "\n\n" : "";
    const suffix = input.value[end] === "\n" ? "" : "\n";
    input.setRangeText(prefix+fence+"\n"+code+"\n"+fence+suffix,start,end,"end");
    const cursor = start+prefix.length+fence.length+1;
    input.setSelectionRange(cursor,cursor+code.length); input.focus(); markDirty(); return;
  }
  const input = $("body"), start=input.selectionStart,end=input.selectionEnd, [before,after]=formats[key];
  const prefix = after === "" && start>0 && input.value[start-1] !== "\n" ? "\n" + before : before;
  input.setRangeText(prefix+input.value.slice(start,end)+after,start,end,"select");
  input.setSelectionRange(start+prefix.length,end+prefix.length); input.focus(); markDirty();
}
for(const button of document.querySelectorAll("[data-format]")) {
  button.onmousedown = event => event.preventDefault();
  button.onclick = () => format(button.dataset.format);
}
$("photo-upload").onclick = () => $("photo-file").click();
$("photo-file").onchange = async () => {
  const file = $("photo-file").files[0]; $("photo-file").value = "";
  if (!file || busy || !selected) return;
  setBusy(true);
  let bitmap;
  try {
    bitmap = await createImageBitmap(file);
    const scale = Math.min(1,1600/Math.max(bitmap.width,bitmap.height));
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1,Math.round(bitmap.width*scale)); canvas.height = Math.max(1,Math.round(bitmap.height*scale));
    canvas.getContext("2d").drawImage(bitmap,0,0,canvas.width,canvas.height);
    let encoded;
    for (const quality of [.88,.75,.60,.40]) {
      encoded = canvas.toDataURL("image/jpeg",quality).split(",")[1];
      if (encoded.length <= 1333332) break;
    }
    const photo = await api("/photos","POST",{data:encoded});
    const input = $("body");
    input.setRangeText(`\n![Photo](/api/photos/${photo.id})\n`,input.selectionStart,input.selectionEnd,"end");
    markDirty();
  } catch(e) { $("workspace-message").textContent=e.message; }
  finally { bitmap?.close(); setBusy(false); }
};
$("note-link").onclick = () => {
  const choices = notes.filter(n=>n.id!==selected?.id);
  if (!choices.length) return;
  const choice = prompt("Choose the number of the note to link:\n"+choices.map((n,i)=>`${i+1}. ${n.title || "Untitled"}`).join("\n"));
  const note = choices[Number(choice)-1]; if(!note) return;
  const label = (note.title || "Untitled").replace(/[\[\]\r\n]/g," ");
  const input = $("body"); input.setRangeText(`[${label}](/note/${note.id})`,input.selectionStart,input.selectionEnd,"end"); input.focus();markDirty();
};
$("body").onkeydown = event => {
  if((event.ctrlKey || event.metaKey) && ["b","i"].includes(event.key.toLowerCase())) { event.preventDefault(); format(event.key.toLowerCase()==="b"?"bold":"italic"); }
};
function inline(parent, value) {
  // A deliberately small safe Markdown preview: text is never interpreted as HTML.
  const rex = /(!\[[^\]]*\]\(\/api\/photos\/[a-f0-9-]{36}\)|\*\*[^*]+\*\*|~~[^~]+~~|_[^_]+_|`[^`]+`|\[[^\]]+\]\([^)]+\))/g;
  let start=0;
  for(const match of value.matchAll(rex)) {
    parent.append(document.createTextNode(value.slice(start,match.index)));
    const token=match[0]; let tag,content;
    if(token.startsWith("![")) {
      const image = document.createElement("img");
      image.alt = token.slice(2,token.indexOf("]"));
      image.src = token.slice(token.indexOf("(")+1,-1);
      image.className = "note-photo";
      parent.append(image); start=match.index+token.length; continue;
    }
    if(token.startsWith("**")) {tag="strong";content=token.slice(2,-2);}
    else if(token.startsWith("~~")) {tag="s";content=token.slice(2,-2);}
    else if(token.startsWith("_")) {tag="em";content=token.slice(1,-1);}
    else if(token.startsWith("`")) {tag="code";content=token.slice(1,-1);}
    else {
      const label = token.slice(1,token.indexOf("]")); const destination = token.slice(token.indexOf("(")+1,-1);
      const internal = destination.match(/^\/note\/([a-f0-9-]{36})$/);
      if (internal) {
        const link = document.createElement("button"); link.className = "link"; link.textContent = label;
        link.onclick = () => { const note = notes.find(n=>n.id===internal[1]); if(note) openSelected(note); else $("workspace-message").textContent="Linked note unavailable."; };
        parent.append(link); start=match.index+token.length; continue;
      }
      tag="span";content=label+" ("+destination+")";
    }
    const node=document.createElement(tag); node.textContent=content; parent.append(node); start=match.index+token.length;
  }
  parent.append(document.createTextNode(value.slice(start)));
}
function renderPreview() {
  const target=$("preview"); target.replaceChildren();
  if (selected?.kind === "canvas") {
    try {
      const strokes = $("body").value ? JSON.parse($("body").value).strokes : [];
      const ns = "http://www.w3.org/2000/svg";
      const svg = document.createElementNS(ns,"svg"); svg.classList.add("canvas-preview");
      let minX=0,minY=0,maxX=100,maxY=100;
      for (const item of strokes) {
        if (!item.points?.length) continue;
        for (const [x,y] of item.points) { minX=Math.min(minX,x); minY=Math.min(minY,y); maxX=Math.max(maxX,x); maxY=Math.max(maxY,y); }
        const [x,y]=item.points[0], [u,v]=item.points[item.points.length-1];
        let shape;
        if (item.tool==="rectangle") {
          shape=document.createElementNS(ns,"rect"); shape.setAttribute("x",Math.min(x,u)); shape.setAttribute("y",Math.min(y,v)); shape.setAttribute("width",Math.abs(u-x)); shape.setAttribute("height",Math.abs(v-y));
        } else if(item.tool==="ellipse") {
          shape=document.createElementNS(ns,"ellipse"); shape.setAttribute("cx",(x+u)/2);shape.setAttribute("cy",(y+v)/2);shape.setAttribute("rx",Math.abs(u-x)/2);shape.setAttribute("ry",Math.abs(v-y)/2);
        } else {
          shape=document.createElementNS(ns,"polyline"); shape.setAttribute("points",item.points.map(p=>p.join(",")).join(" "));
        }
        shape.setAttribute("stroke","#"+(item.color & 0xffffff).toString(16).padStart(6,"0"));
        shape.setAttribute("stroke-width","3"); shape.setAttribute("stroke-linecap","round"); shape.setAttribute("fill","none"); svg.append(shape);
      }
      svg.setAttribute("viewBox",`${minX-10} ${minY-10} ${maxX-minX+20} ${maxY-minY+20}`);
      target.append(svg);
    } catch(e) { target.textContent = "Canvas could not be displayed."; }
    return;
  }
  const lines=$("body").value.split(/\r?\n/);
  function codeCard(language, code) {
    const card = document.createElement("section"); card.className = "code-card";
    const toolbar = document.createElement("div"); toolbar.className = "code-card-toolbar";
    const label = document.createElement("span"); label.textContent = language || "Plain text";
    const copy = document.createElement("button"); copy.type="button"; copy.textContent="Copy code";
    const pre = document.createElement("pre"), content = document.createElement("code");
    content.textContent=code; pre.append(content);
    copy.onclick=async()=>{
      try {
        if (navigator.clipboard?.writeText) await navigator.clipboard.writeText(code);
        else {
          const range=document.createRange();range.selectNodeContents(content);
          const selection=window.getSelection();selection.removeAllRanges();selection.addRange(range);
          if(!document.execCommand("copy")) { copy.textContent="Selected · copy manually";return; }
          selection.removeAllRanges();
        }
        copy.textContent="Copied";
        setTimeout(()=>{copy.textContent="Copy code";},1500);
      } catch (_) {
        const range=document.createRange();range.selectNodeContents(content);
        const selection=window.getSelection();selection.removeAllRanges();selection.addRange(range);
        copy.textContent="Selected · copy manually";
      }
    };
    toolbar.append(label,copy);card.append(toolbar,pre);target.append(card);
  }
  const pipeCells=line=>line.trim().slice(1,-1).split(/(?<!\\)\|/).map(s=>s.trim().replace(/\\\|/g,"|"));
  const tableLine=line=>line?.trim().startsWith("|")&&line.trim().endsWith("|");
  for(let index=0;index<lines.length;index++) {
    let line=lines[index];
    const fence=line.match(/^ {0,3}(`{3,}|~{3,})(.*)$/);
    if(fence && !(fence[1].startsWith("`") && fence[2].includes("`"))) {
      const closing=new RegExp("^ {0,3}"+fence[1][0]+"{"+fence[1].length+",}[ \t]*$");
      const code=[];
      while(index+1<lines.length && !closing.test(lines[index+1])) code.push(lines[++index]);
      if(index+1<lines.length) index++;
      codeCard(fence[2].trim(),code.join("\n"));continue;
    }
    if(tableLine(line)&&tableLine(lines[index+1])&&pipeCells(lines[index+1]).every(c=>/^:?-{3,}:?$/.test(c))){
      const headers=pipeCells(line), widths=pipeCells(lines[++index]);
      const wrapper=document.createElement("div");wrapper.className="table-scroll";
      const table=document.createElement("table");const cols=document.createElement("colgroup");
      for(let c=0;c<headers.length;c++){const col=document.createElement("col");const d=(widths[c]||"---").replace(/:/g,"").length;col.setAttribute("width",d<=3?120:Math.min(260,Math.max(80,d*10)));cols.append(col);}
      table.append(cols);
      const head=document.createElement("tr");headers.forEach(value=>{const th=document.createElement("th");inline(th,value);head.append(th);});table.append(head);
      while(tableLine(lines[index+1])){
        const cells=pipeCells(lines[++index]), row=document.createElement("tr");
        for(let c=0;c<headers.length;c++){const td=document.createElement("td");inline(td,cells[c]||"");row.append(td);}table.append(row);
      }
      wrapper.append(table);target.append(wrapper);continue;
    }
    let tag="div"; const heading=line.match(/^(#{1,6}) /);
    if(heading) {tag="h"+heading[1].length;line=line.slice(heading[0].length);}
    else if(line.startsWith("> ")) {tag="blockquote";line=line.slice(2);}
    else if(line.startsWith("- [ ] ")) line="☐ "+line.slice(6);
    else if(line.startsWith("- [x] ")) line="☑ "+line.slice(6);
    else if(line.startsWith("- ")) line="• "+line.slice(2);
    const element=document.createElement(tag); inline(element,line); target.append(element);
  }
}
$("preview-toggle").onclick = () => {
  preview=!preview;show("body",!preview);show("preview",preview);
  $("preview-toggle").textContent=preview?"Edit":"Preview";if(preview) renderPreview();
};

function editSpan(base, value) {
  let start=0, suffix=0;
  while(start<Math.min(base.length,value.length)&&base[start]===value[start]) start++;
  while(suffix<Math.min(base.length,value.length)-start&&base[base.length-suffix-1]===value[value.length-suffix-1]) suffix++;
  return {start,end:base.length-suffix,inserted:value.slice(start,value.length-suffix)};
}
function mergeDraft(base, remote, local) {
  if(remote===base||local===remote) return local;
  if(local===base) return remote;
  const a=editSpan(base,remote), b=editSpan(base,local);
  if(a.start===a.end&&a.start===b.start&&b.start===b.end) return base.slice(0,a.start)+a.inserted+b.inserted+base.slice(a.start);
  let first,second;
  if(a.start<b.start&&a.end<=b.start) {first=a;second=b;}
  else if(b.start<a.start&&b.end<=a.start){first=b;second=a;}
  else return null;
  return base.slice(0,first.start)+first.inserted+base.slice(first.end,second.start)+second.inserted+base.slice(second.end);
}
function noteTags(){ return $("tags").value.split(",").map(t=>t.trim()).filter(Boolean); }
function metaChanged(n){return !!n.archived!==$("archived").checked||!!n.pinned!==$("pinned").checked||
  JSON.stringify(n.tags||[])!==JSON.stringify(noteTags());}
function updateInput(input,value){
  if(input.value===value)return;
  const edit=editSpan(input.value,value),start=input.selectionStart,end=input.selectionEnd;
  const map=i=>i<edit.start?i:i>=edit.end?i+edit.inserted.length-(edit.end-edit.start):edit.start+edit.inserted.length;
  input.value=value;input.setSelectionRange(Math.max(0,map(start)),Math.max(0,map(end)));
}
function stopLive(message){
  conflict=true;$("save-state").textContent=message;show("save-copy",true);show("reload-conflict",true);$("save").disabled=true;
}
async function liveSync(){
  if(!status?.live_sync||!selected||busy||syncing||conflict||selected.locked||selected.kind==="canvas"||document.hidden) return;
  const base=selected, sentTitle=$("title").value,sentBody=$("body").value;
  // Metadata edits are deliberately submitted with explicit Save (version check).
  if(metaChanged(base))return;
  const editing=sentTitle!==base.title||sentBody!==base.body;
  if(!editing&&!base.id)return;
  syncing=true;if(editing)$("save-state").textContent="Syncing…";
  try{
    const data={title:sentTitle,body:sentBody,version:base.version,base_title:base.title,base_body:base.body};
    const saved=editing?await api(base.id?"/notes/"+base.id:"/notes",base.id?"PUT":"POST",data):await api("/notes/"+base.id);
    const title=mergeDraft(sentTitle,saved.title,$("title").value),body=mergeDraft(sentBody,saved.body,$("body").value);
    const localMetadataEdited=metaChanged(base);
    selected=saved;
    if(editing||saved.version!==base.version){notes=[saved,...notes.filter(n=>n.id!==saved.id)];renderList();}
    if(title===null||body===null){dirty=true;stopLive("Concurrent edits overlap. Draft kept.");return;}
    updateInput($("title"),title);updateInput($("body"),body);
    if(!localMetadataEdited){$("tags").value=(saved.tags||[]).join(", ");$("pinned").checked=!!saved.pinned;$("archived").checked=!!saved.archived;}
    dirty=title!==saved.title||body!==saved.body||metaChanged(saved);
    show("delete",true);show("lock-note",true);
    $("save-state").textContent=dirty?"Pending changes":"Live · synced";
    if(preview)renderPreview();
  }catch(e){
    if(e.status===423&&!dirty){
      select(null,true);
      try{notes=(await api("/notes")).notes;renderList();}catch(_){notes=notes.filter(n=>n.id!==base.id);renderList();}
      $("workspace-message").textContent="This note was locked on another device.";
    } else if([409,423,404,401].includes(e.status)){stopLive("Sync stopped: "+e.message);}
    else $("save-state").textContent="Offline · draft kept in editor";
  }finally{syncing=false;}
}
$("save-copy").onclick=async()=>{
  if(!selected||busy||syncing)return;
  setBusy(true);
  try{
    const saved=await api("/notes","POST",{title:($("title").value+" (conflict copy)").slice(0,250),body:$("body").value});
    notes=[saved,...notes];select(saved,true);
  }catch(e){$("workspace-message").textContent=e.message;}finally{setBusy(false);}
};
$("reload-conflict").onclick=async()=>{
  if(!confirm("Discard the unsynced local draft?"))return;
  setBusy(true);
  try{notes=(await api("/notes")).notes;const latest=notes.find(n=>n.id===selected?.id);select(latest&&!latest.locked?latest:null,true);}
  catch(e){$("workspace-message").textContent=e.message;}finally{setBusy(false);}
};
setInterval(liveSync,700);

window.addEventListener("beforeunload",event=>{if(dirty){event.preventDefault();event.returnValue="";}});
boot();
