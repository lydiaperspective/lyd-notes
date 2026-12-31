"use strict";
const $=id=>document.getElementById(id);
const show=(id,value)=>{$(id).hidden=!value;};
const msg=value=>{$("workspace-message").textContent=value||"";};
let status,mode="login",user=null,notes=[],selected=null,dirty=false,busy=false,syncTask=null,conflict=false,rawMode=false,loaded=false,listSignature="",listError="",listAt=0,listLoading=false,sessionExpired=false,contextNote=null;
let drawingSession=null;
const rich=new LydRichEditor($("rich-document"),body=>{$("body").value=body;markDirty();},id=>openLink(id),msg,block=>openDrawing(block));
const canvas=new LydCanvas($("drawing"),body=>{if(drawingSession){drawingSession.draft=body;drawingFeedback("");}else{$("body").value=body;markDirty();}},value=>drawingSession?drawingFeedback(value):msg(value));
const reminders=new LydReminders();
async function api(path,method="GET",data){
 const c=new AbortController(),timeout=setTimeout(()=>c.abort(),15000);
 try{const res=await fetch("/api"+path,{method,signal:c.signal,credentials:"same-origin",cache:"no-store",headers:{"X-Lyd-Client":"web",...(data!==undefined?{"Content-Type":"application/json"}:{})},...(data!==undefined?{body:JSON.stringify(data)}:{})});let result;try{result=await res.json();}catch(_){throw Object.assign(new Error("Server returned an invalid response ("+res.status+"). Check the server version."),{status:res.status});}if(!res.ok)throw Object.assign(new Error(result.error||"Request failed"),{status:res.status});return result;}finally{clearTimeout(timeout);}
}
function authMode(next){mode=next;$("auth-title").textContent={setup:"Create administrator",login:"Welcome back",register:"Create an account"}[mode];$("auth-description").textContent={setup:"Set up the first account on your notes server.",login:"Sign in to the same account used on Android.",register:"Create your personal notes workspace."}[mode];$("auth-submit").textContent={setup:"Create administrator",login:"Sign in",register:"Create account"}[mode];$("auth-switch").textContent=mode==="login"?"Create an account":"Already have an account? Sign in";$("password").autocomplete=mode==="login"?"current-password":"new-password";$("password").minLength=mode==="login"?0:8;show("auth-switch",mode!=="setup"&&status.registration_enabled);show("auth-form",true);}
async function boot(){
 show("auth",true);show("workspace",false);show("logout",false);show("retry",false);show("auth-form",false);$("identity").textContent="";$("connection").textContent="";$("auth-message").textContent="";
 try{status=await api("/status");if(!status.setup_required){try{await enter((await api("/me")).user);return;}catch(e){if(e.status!==401)throw e;}}authMode(status.setup_required?"setup":"login");}catch(e){$("auth-title").textContent="Server unavailable";$("auth-description").textContent="Check the connection and try again.";$("auth-message").textContent=e.message;show("retry",true);}
}
async function enter(profile){
 user=profile;sessionExpired=false;notes=[];loaded=false;listSignature="";listError="";listAt=0;$("identity").textContent=user.username+(user.role==="admin"?" · Admin":"");$("search").value="";$("show-archive").checked=false;$("tag-filter").value="";reminders.enter(user);show("auth",false);show("workspace",true);show("logout",true);select(null);await refreshList(true);
}
$("retry").onclick=boot;
$("auth-switch").onclick=()=>{$("auth-message").textContent="";authMode(mode==="login"?"register":"login");};
$("auth-form").onsubmit=async e=>{e.preventDefault();$("auth-submit").disabled=true;$("auth-message").textContent="";try{const result=await api("/auth/"+mode,"POST",{username:$("username").value.trim(),password:$("password").value});$("password").value="";await enter(result.user);}catch(e){$("auth-message").textContent=e.message;if(mode==="setup"&&e.status===409){try{status=await api("/status");if(!status.setup_required)authMode("login");}catch(_){}}}finally{$("auth-submit").disabled=false;}};
const ordinary=()=>selected&&selected.kind!=="canvas";
const noteTags=()=>$("tags").value.split(",").map(t=>t.trim()).filter(Boolean);
const snapshot=()=>({title:$("title").value,body:$("body").value,kind:selected?.kind||"text",archived:$("archived").checked,pinned:$("pinned").checked,tags:noteTags()});
function metaChanged(base,value=snapshot()){return !!base.archived!==value.archived||!!base.pinned!==value.pinned||JSON.stringify(base.tags||[])!==JSON.stringify(value.tags);}
function changed(base,value=snapshot()){return base.title!==value.title||base.body!==value.body||metaChanged(base,value);}
function wordCount(){const body=LydDrawingBlocks.summarize($("body").value);$("word-count").textContent=ordinary()?(body.trim()?body.trim().split(/\s+/).length:0)+" words":"";}
function markDirty(){if(!selected)return;dirty=changed(selected);$("save-state").textContent=dirty?"Unsaved changes":selected.id?"Synced":"New draft";wordCount();}
function setBusy(value){
 busy=value;for(const id of ["new-note","new-canvas","refresh","save","delete","logout","title","body","preview-toggle","tags","pinned","archived","note-link","photo-upload","drawing-insert","lock-note","export-backup","restore-backup","heading","canvas-tool","canvas-color","finger-draw","undo-stroke","reset-canvas"])$(id).disabled=value;
 $("save").disabled=value||conflict;document.querySelectorAll("[data-format]").forEach(b=>b.disabled=value);rich.setEnabled(!value);canvas.enabled=!value;canvas.updateControls();$("canvas-save").disabled=value||conflict;
}
function setBody(value,force=false){const input=$("body");if(input.value!==value){if(rawMode&&document.activeElement===input)updateInput(input,value);else input.value=value;}if(selected?.kind==="canvas"){if(force)canvas.set(value);}else if(!rawMode)rich.set(value,force);wordCount();}
function select(note){
 if(drawingSession)closeDrawing();
 if(selected?.locked&&selected.id!==note?.id)api("/notes/"+selected.id+"/relock","POST",{}).catch(()=>{});
 selected=note;dirty=false;conflict=false;rawMode=false;rich.clear();canvas.focus(false);canvas.clear();show("empty",!note);show("document",!!note);$("workspace").classList.toggle("has-note",!!note);show("save-copy",false);show("reload-conflict",false);show("body",false);show("toolbar",!!note&&note.kind!=="canvas");show("rich-document",!!note&&note.kind!=="canvas");show("canvas-editor",note?.kind==="canvas");$("preview-toggle").textContent="Markdown";$("heading").value="";
 if(note){$("title").value=note.title;$("tags").value=(note.tags||[]).join(", ");$("pinned").checked=!!note.pinned;$("archived").checked=!!note.archived;setBody(note.body,true);$("save-state").textContent=note.id?"Synced":"New draft";show("delete",!!note.id);show("lock-note",!!note.id);$("lock-note").textContent=note.locked?"Remove password lock":"Lock note";}
 else{$("title").value="";$("body").value="";$("tags").value="";}
 setBusy(busy);msg("");renderList(true);
}
function redact(n){return n.locked?{...n,body:""}:n;}
function updateNotes(n){notes=[redact(n),...notes.filter(x=>x.id!==n.id)];renderList();}
function normalize(n){if(!n||typeof n.id!=="string")return null;return {...n,title:typeof n.title==="string"?n.title:"",body:n.locked?"":typeof n.body==="string"?n.body:"",tags:Array.isArray(n.tags)?n.tags.filter(t=>typeof t==="string"):[],kind:n.kind==="canvas"?"canvas":"text"};}
function listStatus(){
 if(!loaded)$("list-status").textContent=listError?"Couldn't load notes":"Loading notes…";
 else $("list-status").textContent=listError?"Offline · showing last loaded notes":notes.length+" "+(notes.length===1?"note":"notes")+" on server";
 $("connection").textContent=listError?"Offline":loaded?"Connected":"Connecting…";
}
function renderList(force=false){
 listStatus();const list=$("note-list"),q=$("search").value.trim().toLowerCase(),archived=$("show-archive").checked,tag=$("tag-filter").value;
 const sig=JSON.stringify([notes.map(n=>[n.id,n.version,n.title,n.body,n.archived,n.pinned,n.locked,n.tags,n.kind]),selected?.id,q,archived,tag,loaded,listError]);
 if(!force&&listSignature===sig)return;listSignature=sig;
 $("all-notes").setAttribute("aria-pressed",String(!archived));$("archive-view").setAttribute("aria-pressed",String(archived));
 $("tag-filter").replaceChildren(new Option("All tags",""));for(const t of [...new Set(notes.flatMap(n=>n.tags||[]))].sort())$("tag-filter").add(new Option(t,t));$("tag-filter").value=tag;if($("tag-filter").selectedIndex<0)$("tag-filter").value="";
 const filtered=notes.filter(n=>!!n.archived===archived&&(!$("tag-filter").value||n.tags.includes($("tag-filter").value))&&[n.title,n.locked||n.kind==="canvas"?"":n.body,...n.tags].join("\n").toLowerCase().includes(q)).sort((a,b)=>Number(!!b.pinned)-Number(!!a.pinned)||Number(b.updated_at)-Number(a.updated_at));
 const fragment=document.createDocumentFragment();
 for(const n of filtered){
  const row=document.createElement("div"),open=document.createElement("button"),title=document.createElement("strong"),date=document.createElement("small"),excerpt=document.createElement("span"),tags=document.createElement("span"),actions=document.createElement("button");
  row.className="note-row";row.classList.toggle("active",selected?.id===n.id);open.className="note-open";title.textContent=(n.locked?"🔒 ":n.kind==="canvas"?"◇ ":"")+(n.pinned?"📌 ":"")+(n.title||"Untitled");
  date.textContent=new Date(Number(n.updated_at)).toLocaleString();excerpt.className="excerpt";excerpt.textContent=n.locked?"Password protected":n.kind==="canvas"?"Canvas drawing":LydDrawingBlocks.summarize(n.body).replace(/!\[[^\]]*\]\([^)]+\)/g,"[Photo]").replace(/\s+/g," ").slice(0,140);tags.className="tags";tags.textContent=n.tags.map(t=>"#"+t).join("  ");open.append(title,date);if(excerpt.textContent)open.append(excerpt);if(tags.textContent)open.append(tags);
  open.onclick=()=>openSelected(n.id);actions.className="note-actions";actions.textContent="⋯";actions.title="Note actions";actions.setAttribute("aria-label","Actions for "+(n.title||"Untitled"));actions.onclick=()=>showActions(n.id);open.oncontextmenu=e=>{e.preventDefault();showActions(n.id);};
  let hold,start;open.onpointerdown=e=>{start=[e.clientX,e.clientY];hold=setTimeout(()=>{showActions(n.id);},650);};open.onpointermove=e=>{if(start&&Math.hypot(e.clientX-start[0],e.clientY-start[1])>8)clearTimeout(hold);};open.onpointerup=open.onpointercancel=open.onpointerleave=()=>clearTimeout(hold);
  row.append(open,actions);fragment.append(row);
 }
 if(!filtered.length){const p=document.createElement("p");p.className="list-empty";p.textContent=!loaded?(listError?"Couldn't load notes. Use Refresh to try again.":"Loading notes…"):notes.length?(q||tag?"No matching notes. Clear the filters.":archived?"No archived notes.":"No active notes. Check Archive."):"No notes on this server account yet. Check that Android is using this server and username, rather than a local folder.";fragment.append(p);}
 list.replaceChildren(fragment);
}
function noteList(result){if(!Array.isArray(result?.notes))throw Error("Invalid notes response. Update the server and try again.");return result.notes.map(normalize).filter(Boolean);}
async function refreshList(manual=false){
 if(!user||sessionExpired||listLoading||(!manual&&(busy||syncTask||document.hidden)))return;
 const account=user;const selectionAtStart=selected;listLoading=true;listAt=Date.now();if(manual)$("refresh").classList.add("spinning");listStatus();
 try{const next=noteList(await api("/notes"));if(user!==account)return;if(selected!==selectionAtStart&&syncTask)return;notes=next;loaded=true;listError="";renderList();
  // Handle deletion/locking while no draft is at risk; pending edits are handled by save.
  if(selected?.id&&!dirty&&!busy&&!syncTask&&!selected.locked){const found=notes.find(n=>n.id===selected.id);if(!found||found.locked){select(null);msg(found?"This note was locked on another device.":"This note was removed on another device.");}}
 }catch(e){if(user!==account)return;listError=e.message;renderList();if(manual)msg("Could not load notes: "+e.message);if(e.status===401)expired();}
 finally{listLoading=false;$("refresh").classList.remove("spinning");listStatus();}
}
function expired(){sessionExpired=true;listError="Session expired";$("connection").textContent="Sign in again";if(dirty){stopLive("Session expired · draft kept. Copy the draft before signing in again.");msg("Copy your unsaved draft before signing in again.");}else{notes=[];select(null);msg("Session expired. Sign in again.");}}
$("refresh").onclick=()=>refreshList(true);$("search").oninput=()=>renderList(true);$("tag-filter").onchange=()=>renderList(true);
$("all-notes").onclick=()=>{$("show-archive").checked=false;renderList(true);};
$("archive-view").onclick=()=>{$("show-archive").checked=true;renderList(true);};
let pullStart=null;$("note-list").addEventListener("touchstart",e=>{if($("note-list").scrollTop===0&&e.touches.length===1)pullStart=e.touches[0].clientY;},{passive:true});$("note-list").addEventListener("touchend",e=>{if(pullStart!==null&&e.changedTouches[0].clientY-pullStart>65)refreshList(true);pullStart=null;},{passive:true});
function askPassword(title){return new Promise(resolve=>{const d=$("password-dialog"),input=$("note-password");$("password-title").textContent=title;input.value="";d.returnValue="";$("password-cancel").onclick=()=>d.close("cancel");d.addEventListener("close",()=>{const value=d.returnValue==="confirm"?input.value:null;input.value="";resolve(value);},{once:true});d.showModal();input.focus();});}
async function canNavigate(){
 if(busy)return false;if(syncTask)await syncTask;if(busy)return false;
 if(!dirty)return true;if(!conflict&&!sessionExpired){if(await save(true))return true;}
 return confirm("The draft has not synced. Discard these unsaved changes?");
}
async function openSelected(id){
 if($("actions-dialog").open)return;if(selected?.id===id)return;
 if(!await canNavigate())return;let n=notes.find(n=>n.id===id);if(!n){await refreshList(true);n=notes.find(n=>n.id===id);}if(!n){msg("Linked note unavailable.");return;}
 setBusy(true);
 try{if(n.locked){const password=await askPassword("Unlock note");if(password===null)return;n=await api("/notes/"+id+"/unlock","POST",{password});}else n=await api("/notes/"+id);
  select(n);
 }catch(e){msg(e.message);if(e.status===401)expired();}finally{setBusy(false);}
}
async function openLink(id){if(!user)return;await openSelected(id);}
async function newNote(kind){if(await canNavigate()){select({id:null,title:"",body:"",version:0,kind,archived:false,pinned:false,tags:[],locked:false});$("title").focus();}}
$("new-note").onclick=()=>newNote("text");$("new-canvas").onclick=()=>newNote("canvas");$("back-list").onclick=async()=>{if(await canNavigate())select(null);};
$("title").oninput=$("tags").oninput=markDirty;$("pinned").onchange=$("archived").onchange=markDirty;$("body").oninput=markDirty;
function editSpan(base,value){let start=0,suffix=0;while(start<Math.min(base.length,value.length)&&base[start]===value[start])start++;while(suffix<Math.min(base.length,value.length)-start&&base[base.length-suffix-1]===value[value.length-suffix-1])suffix++;return{start,end:base.length-suffix,inserted:value.slice(start,value.length-suffix)};}
function mergeDraft(base,remote,local){if(remote===base||local===remote)return local;if(local===base)return remote;if(LydDrawingBlocks.conflict(base,remote,local))return null;const a=editSpan(base,remote),b=editSpan(base,local);if(a.start===a.end&&a.start===b.start&&b.start===b.end)return base.slice(0,a.start)+a.inserted+b.inserted+base.slice(a.start);let first,second;if(a.start<b.start&&a.end<=b.start){first=a;second=b;}else if(b.start<a.start&&b.end<=a.start){first=b;second=a;}else return null;return base.slice(0,first.start)+first.inserted+base.slice(first.end,second.start)+second.inserted+base.slice(second.end);}
function updateInput(input,value){if(input.value===value)return;const edit=editSpan(input.value,value),start=input.selectionStart,end=input.selectionEnd;const map=i=>i<edit.start?i:i>=edit.end?i+edit.inserted.length-(edit.end-edit.start):edit.start+edit.inserted.length;input.value=value;if(start!==null&&end!==null)input.setSelectionRange(Math.max(0,map(start)),Math.max(0,map(end)));}
function stopLive(message){conflict=true;$("save-state").textContent=message;show("save-copy",true);show("reload-conflict",true);$("save").disabled=true;$("canvas-save").disabled=true;}
function savedMetadata(n){$("tags").value=(n.tags||[]).join(", ");$("pinned").checked=!!n.pinned;$("archived").checked=!!n.archived;}
async function save(explicit=false){
 if(!selected||conflict||sessionExpired)return false;
 if(syncTask){await syncTask;if(!dirty&&selected?.id)return true;if(conflict)return false;}
 if(busy)return false;
 const base=selected,sent=snapshot(),editing=changed(base,sent);
 if(!editing&&base.id&&explicit)return true;
 if(!editing&&!base.id&&!explicit)return true;
 if(!explicit&&(base.locked||base.kind==="canvas"||!status?.live_sync))return false;
 if(explicit)setBusy(true);
 const job=async()=>{
  if(editing||!base.id)$("save-state").textContent="Syncing…";
  try{
   let data={title:sent.title,body:sent.body,version:base.version};
   if(!base.id||metaChanged(base,sent)||base.kind==="canvas"||base.locked){data={...data,kind:sent.kind,archived:sent.archived,pinned:sent.pinned,tags:sent.tags};}else{data.base_title=base.title;data.base_body=base.body;}
   const remote=editing||!base.id?await api(base.id?"/notes/"+base.id:"/notes",base.id?"PUT":"POST",data):await api("/notes/"+base.id);
   if(selected!==base)return false;
   const local=snapshot(),title=mergeDraft(sent.title,remote.title,local.title),body=mergeDraft(sent.body,remote.body,local.body);
   const locallyEditedMeta=metaChanged(sent,local);
   selected=remote;updateNotes(remote);
   if(title===null||body===null){dirty=true;stopLive("Concurrent edits overlap · draft kept");return false;}
   updateInput($("title"),title);setBody(body,base.kind==="canvas"&&body!==sent.body);
   if(!locallyEditedMeta)savedMetadata(remote);
   dirty=changed(remote);show("delete",true);show("lock-note",true);$("lock-note").textContent=remote.locked?"Remove password lock":"Lock note";$("save-state").textContent=dirty?"Pending changes":remote.locked||remote.kind==="canvas"?"Synced":"Live · synced";return !dirty;
  }catch(e){if([409,423,404,401].includes(e.status)){if(!dirty&&[423,404].includes(e.status)){select(null);msg(e.message);refreshList(true);}else stopLive("Sync stopped · "+e.message);if(e.status===401)expired();}else{$("save-state").textContent="Offline · draft kept";if(explicit)msg(e.message);}return false;}
 };
 syncTask=job();try{return await syncTask;}finally{syncTask=null;if(explicit)setBusy(false);}
}
$("save").onclick=()=>save(true);$("canvas-save").onclick=()=>{if(drawingSession)applyDrawing();else if(!conflict)save(true);};
function drawingFeedback(message,copy=false){
 const f=$("drawing-feedback");if(!f)return;f.replaceChildren();f.hidden=!message;
 if(message){f.append(document.createTextNode(message));if(copy){const b=document.createElement("button");b.textContent="Insert as new drawing";b.onclick=()=>applyDrawing(true);f.append(b);}}
}
function openDrawing(block=null){
 if(!ordinary()||busy||conflict||drawingSession)return;
 const base=$("body").value,original=block?.code??null;
 const draft=original??LydCanvas.blank();
 drawingSession={id:block?.id??LydDrawingBlocks.id(),base,original,draft,initial:draft,offset:rawMode?$("body").selectionEnd:rich.drawingOffset()};
 const d=$("drawing-dialog"),feedback=document.createElement("div");feedback.id="drawing-feedback";feedback.hidden=true;
 d.append($("canvas-editor"),feedback);show("canvas-editor",true);$("canvas-fullscreen").textContent="Cancel";$("canvas-fullscreen").onclick=requestDrawingClose;$("canvas-save").textContent="Done";$("canvas-state").textContent="Handwriting & drawing";
 d.showModal();canvas.set(draft);canvas.updateControls();requestAnimationFrame(()=>{if(original!==null)canvas.fit();else canvas.draw();});
}
function requestDrawingClose(){
 if(!drawingSession)return;
 if(drawingSession.draft!==drawingSession.initial&&!confirm("Discard changes to this drawing?"))return;
 closeDrawing();
}
function closeDrawing(){
 const d=$("drawing-dialog");drawingSession=null;
 if(d.open)d.close();$("document").insertBefore($("canvas-editor"),$("document").querySelector(".editor-footer"));$("drawing-feedback")?.remove();
 $("canvas-fullscreen").textContent="⛶ Full screen";$("canvas-fullscreen").onclick=()=>canvas.focus(!canvas.focused,true);$("canvas-save").textContent="Save drawing";
 show("canvas-editor",selected?.kind==="canvas");canvas.clear();
}
function applyDrawing(asCopy=false){
 if(!drawingSession||busy||!canvas.valid)return;
 const s=drawingSession,body=$("body").value,edit=editSpan(s.base,body),offset=s.offset<edit.start?s.offset:s.offset>=edit.end?s.offset+edit.inserted.length-(edit.end-edit.start):edit.start+edit.inserted.length;
 const result=s.original!==null&&!asCopy?LydDrawingBlocks.replace(body,s.id,s.original,s.draft):LydDrawingBlocks.insert(body,Math.max(0,Math.min(body.length,offset)),asCopy?LydDrawingBlocks.id():s.id,s.draft);
 if(result===null){drawingFeedback("Could not apply the drawing. It may have changed or the note is at its size limit.",s.original!==null&&!asCopy);return;}
 closeDrawing();rawMode=false;show("body",false);show("rich-document",true);$("preview-toggle").textContent="Markdown";setBody(result,true);markDirty();
}
$("drawing-dialog").addEventListener("cancel",e=>{e.preventDefault();requestDrawingClose();});
$("drawing-insert").onclick=()=>openDrawing();

$("save-copy").onclick=async()=>{if(!selected||busy||syncTask||sessionExpired)return;setBusy(true);try{const data=snapshot();const n=await api("/notes","POST",{...data,title:(data.title+" (conflict copy)").slice(0,250)});updateNotes(n);select(n);}catch(e){msg(e.message);}finally{setBusy(false);}};
$("reload-conflict").onclick=async()=>{if(busy||!confirm("Discard the unsynced local draft?"))return;setBusy(true);try{const latest=selected?.id?await api("/notes/"+selected.id):null;select(latest);await refreshList(true);}catch(e){if([404,423].includes(e.status))select(null);msg(e.message);}finally{setBusy(false);}};
$("lock-note").onclick=async()=>{if(!selected?.id||busy)return;if(syncTask)await syncTask;if(dirty&&!await save(true))return;const before=selected;setBusy(true);try{const password=await askPassword(before.locked?"Remove note lock":"Lock note");if(password===null)return;const n=await api("/notes/"+before.id+"/lock","POST",{password,version:before.version,locked:!before.locked});updateNotes(n);select(null);}catch(e){msg(e.message);}finally{setBusy(false);}};
async function removeNote(n){if(!n||busy||!confirm("Delete this note permanently?"))return;if(syncTask)await syncTask;if(selected?.id===n.id&&dirty&&!await canNavigate())return;setBusy(true);try{const current=notes.find(x=>x.id===n.id)||n;if(current.locked&&selected?.id!==current.id)throw Error("Open and unlock this note before deleting.");await api("/notes/"+current.id,"DELETE",{version:selected?.id===current.id?selected.version:current.version});notes=notes.filter(x=>x.id!==current.id);if(selected?.id===current.id)select(null);else renderList();}catch(e){msg(e.message);}finally{setBusy(false);}}
$("delete").onclick=()=>removeNote(selected);
function showActions(id){const n=notes.find(x=>x.id===id),d=$("actions-dialog");if(!n||d.open)return;contextNote=id;$("actions-title").textContent=n.title||"Untitled";$("action-pin").textContent=n.pinned?"Unpin":"Pin";$("action-archive").textContent=n.archived?"Unarchive":"Archive";d.showModal();}
async function actionMeta(field){$("actions-dialog").close();const n=notes.find(x=>x.id===contextNote);if(!n||busy)return;if(n.locked&&selected?.id!==n.id){msg("Open and unlock this note to change its properties.");await openSelected(n.id);return;}if(syncTask)await syncTask;if(selected?.id===n.id){$(field).checked=!$(field).checked;markDirty();await save(true);return;}setBusy(true);try{const fresh=await api("/notes/"+n.id),updated=await api("/notes/"+n.id,"PUT",{title:fresh.title,body:fresh.body,version:fresh.version,[field]:!fresh[field]});updateNotes(updated);}catch(e){msg(e.message);}finally{setBusy(false);}}
$("action-pin").onclick=()=>actionMeta("pinned");$("action-archive").onclick=()=>actionMeta("archived");$("action-delete").onclick=()=>{$("actions-dialog").close();removeNote(notes.find(n=>n.id===contextNote));};
$("logout").onclick=async()=>{if(!await canNavigate())return;setBusy(true);try{await api("/auth/logout","POST",{});}catch(e){if(e.status!==401){msg(e.message);setBusy(false);return;}}user=null;notes=[];reminders.leave();select(null);setBusy(false);await boot();};
$("settings").onclick=()=>$("settings-dialog").showModal();
$("export-backup").onclick=async()=>{try{let backup;try{backup=await api("/backup");}catch(e){if(e.status!==423)throw e;$("settings-dialog").close();const password=await askPassword("Confirm password to export private notes");if(password===null)return;backup=await api("/backup/export","POST",{password});}const url=URL.createObjectURL(new Blob([JSON.stringify(backup)],{type:"application/json"})),link=document.createElement("a");link.href=url;link.download="lyd-notes-backup.json";link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}catch(e){msg(e.message);}};
$("restore-backup").onclick=()=>$("backup-file").click();
$("backup-file").onchange=async()=>{const file=$("backup-file").files[0];$("backup-file").value="";if(!file||busy||!confirm("Restore missing notes? Existing notes will not be overwritten."))return;if(!await canNavigate())return;setBusy(true);try{if(file.size>32000000)throw Error("Backup exceeds 32 MB.");const r=await api("/backup","POST",JSON.parse(await file.text()));$("settings-dialog").close();await refreshList(true);msg("Restored "+r.imported+" notes; skipped "+r.skipped+" existing notes.");}catch(e){msg(e.message);}finally{setBusy(false);}};
$("preview-toggle").onclick=()=>{rawMode=!rawMode;show("body",rawMode);show("rich-document",!rawMode);$("preview-toggle").textContent=rawMode?"Rich text":"Markdown";if(!rawMode)rich.set($("body").value,true);};
function insert(md){if(rawMode){const i=$("body");i.setRangeText(md,i.selectionStart,i.selectionEnd,"end");i.focus();markDirty();}else rich.insertMarkdown(md);}
const formats={bold:["**","**"],italic:["_","_"],strike:["~~","~~"],list:["- ",""],number:["1. ",""],task:["- [ ] ",""],quote:["> ",""],code:[String.fromCharCode(96),String.fromCharCode(96)]};
for(let n=1;n<=6;n++)formats["h"+n]=["#".repeat(n)+" ",""];
function format(key){if(!selected||busy||!ordinary())return;if(!rawMode){rich.format(key);return;}if(key==="table"){insert("\n| Column 1 | Column 2 |\n| --- | --- |\n|  |  |\n");return;}if(key==="codeblock"){const f=String.fromCharCode(96).repeat(3);insert("\n"+f+"\n\n"+f+"\n");return;}const pair=formats[key];if(!pair)return;const i=$("body"),a=i.selectionStart,z=i.selectionEnd;i.setRangeText(pair[0]+i.value.slice(a,z)+pair[1],a,z,"end");i.setSelectionRange(a+pair[0].length,z+pair[0].length);i.focus();markDirty();}
document.querySelectorAll("[data-format]").forEach(b=>{b.onmousedown=e=>e.preventDefault();b.onclick=()=>format(b.dataset.format);});
$("heading").onchange=()=>{format($("heading").value||"paragraph");};
$("photo-upload").onmousedown=e=>e.preventDefault();$("photo-upload").onclick=()=>$("photo-file").click();
$("photo-file").onchange=async()=>{const file=$("photo-file").files[0];$("photo-file").value="";if(!file||busy||!ordinary())return;if(syncTask)await syncTask;setBusy(true);let bitmap;try{bitmap=await createImageBitmap(file);const c=document.createElement("canvas"),scale=Math.min(1,1600/Math.max(bitmap.width,bitmap.height));c.width=Math.max(1,Math.round(bitmap.width*scale));c.height=Math.max(1,Math.round(bitmap.height*scale));c.getContext("2d").drawImage(bitmap,0,0,c.width,c.height);let encoded;for(const q of [.88,.75,.60,.40]){encoded=c.toDataURL("image/jpeg",q).split(",")[1];if(encoded.length<=1333332)break;}const photo=await api("/photos","POST",{data:encoded});setBusy(false);insert("\n![Photo](/api/photos/"+photo.id+")\n");}catch(e){msg(e.message);}finally{bitmap?.close();setBusy(false);}};
function renderLinks(){const list=$("link-list"),q=$("link-search").value.toLowerCase();list.replaceChildren();for(const n of notes.filter(n=>n.id!==selected?.id&&n.title.toLowerCase().includes(q))){const b=document.createElement("button");b.textContent=n.title||"Untitled";b.onclick=()=>{$("link-dialog").close();const label=(n.title||"Untitled").replace(/[\[\]\r\n]/g," ");insert("["+label+"](/note/"+n.id+")");};list.append(b);}if(!list.children.length)list.textContent="No other matching notes.";}
$("note-link").onmousedown=e=>e.preventDefault();$("note-link").onclick=()=>{$("link-search").value="";renderLinks();$("link-dialog").showModal();};$("link-search").oninput=renderLinks;
$("body").onkeydown=e=>{if((e.ctrlKey||e.metaKey)&&["b","i"].includes(e.key.toLowerCase())){e.preventDefault();format(e.key.toLowerCase()==="b"?"bold":"italic");}};
setInterval(()=>{if(!user||sessionExpired||busy||syncTask||drawingSession||document.hidden)return;if(!listLoading&&Date.now()-listAt>=1800){refreshList();return;}if(selected&&!conflict&&!selected.locked&&ordinary()&&status?.live_sync)save(false);},700);
document.addEventListener("visibilitychange",()=>{if(!document.hidden&&!drawingSession)refreshList(true);});
window.addEventListener("beforeunload",e=>{if(dirty||drawingSession&&drawingSession.draft!==drawingSession.initial){e.preventDefault();e.returnValue="";}});
boot();
