"use strict";
// The original Markdown of each block is retained until that block is edited.
(function(){
const tick=String.fromCharCode(96), fence3=tick.repeat(3);
const el=(tag,cls,text)=>{const n=document.createElement(tag);if(cls)n.className=cls;if(text!==undefined)n.textContent=text;return n;};
const button=(text,click,title)=>{const n=el("button",null,text);n.type="button";n.onclick=click;if(title)n.title=title;return n;};
const line=raw=>{const m=raw.match(/^( {0,3}#{1,6} |\s*[-+*] \[[ xX]\] |\s*[-+*] |\s*\d+[.)] |\s*> )/);return {kind:"line",raw,prefix:m?.[0]||"",text:raw.slice(m?.[0].length||0)};};
function cells(raw){const s=raw.trim();return s.startsWith("|")&&s.endsWith("|")?s.slice(1,-1).split(/(?<!\\)\|/).map(c=>c.replace(/^ /,"").replace(/ $/,"").replace(/\\\|/g,"|")):null;}
function tableSource(b){const row=values=>"| "+values.map(v=>v.replace(/\|/g,"\\|").replace(/[\r\n]/g," ")).join(" | ")+" |";return [row(b.rows[0]),row(b.seps),...b.rows.slice(1).map(row)].join("\n");}
function parse(source){
 const lines=source.split("\n"),blocks=[];
 for(let i=0;i<lines.length;i++){
  const start=i,raw=lines[i],f=raw.match(/^ {0,3}(\x60{3,}|~{3,})([^\r]*)\r?$/);
  if(f&&!(f[1][0]===tick&&f[2].includes(tick))){
   const close=new RegExp("^ {0,3}"+f[1][0]+"{"+f[1].length+",}[ \t]*\\r?$"),code=[];
   while(i+1<lines.length&&!close.test(lines[i+1]))code.push(lines[++i]);const complete=i+1<lines.length;if(complete)i++;
   const info=f[2].trim(),id=info.match(/^lyd-drawing ([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})$/)?.[1];
   blocks.push({kind:complete&&id?"drawing":"code",raw:lines.slice(start,i+1).join("\n"),code:complete&&id?code.join("\n").replace(/\r$/,""):code.join("\n"),language:info,fence:f[1],id});continue;
  }
  const photo=raw.trim().match(/^!\[([^\]]*)\]\((\/api\/photos\/[a-f0-9-]{36})\)$/i);
  if(photo){blocks.push({kind:"photo",raw,alt:photo[1],src:photo[2]});continue;}
  const head=cells(raw),sep=i+1<lines.length?cells(lines[i+1]):null;
  if(head&&sep&&head.length===sep.length&&sep.every(v=>/^:?-{3,}:?$/.test(v.trim()))){i++;const rows=[head];while(i+1<lines.length){const r=cells(lines[i+1]);if(!r||r.length!==head.length)break;rows.push(r);i++;}blocks.push({kind:"table",raw:lines.slice(start,i+1).join("\n"),rows,seps:sep.map(s=>s.trim())});continue;}
  blocks.push(line(raw));
 }return blocks;
}
function drawingSource(id,data){return fence3+"lyd-drawing "+id+"\n"+data+"\n"+fence3;}
function ranged(source){let offset=0;return parse(source).map(b=>{const start=offset;offset+=b.raw.length+1;return {...b,start,end:offset-1};});}
function drawingValues(source){
 const result=new Map();if(!source.includes("lyd-drawing "))return result;
 for(const b of parse(source))if(b.kind==="drawing")result.set(b.id,[...(result.get(b.id)||[]),b.code]);return result;
}
window.LydDrawingBlocks={
 summarize(source){return source.includes("lyd-drawing ")?parse(source).map(b=>b.kind==="drawing"?"[Drawing]":b.raw).join("\n"):source;},
 id(){const a=crypto.getRandomValues(new Uint8Array(16));a[6]=(a[6]&15)|64;a[8]=(a[8]&63)|128;const h=Array.from(a,x=>x.toString(16).padStart(2,"0")).join("");return h.slice(0,8)+"-"+h.slice(8,12)+"-"+h.slice(12,16)+"-"+h.slice(16,20)+"-"+h.slice(20);},
 insert(source,offset,id,data){
  if(drawingValues(source).has(id))return null;
  const b=ranged(source).find(b=>offset>=b.start&&offset<=b.end),p=b?b.end:source.length;
  const prefix=p>0&&source[p-1]!=="\n"?"\n\n":"",suffix=source[p]==="\n"?"\n":"\n\n";
  const result=source.slice(0,p)+prefix+drawingSource(id,data)+suffix+source.slice(p);
  return result.length<=250000&&drawingValues(result).has(id)?result:null;
 },
 replace(source,id,expected,data){
  const blocks=ranged(source).filter(b=>b.kind==="drawing"&&b.id===id);if(blocks.length!==1||blocks[0].code!==expected)return null;const b=blocks[0],result=source.slice(0,b.start)+(data===null?"":drawingSource(id,data))+source.slice(b.end);
  return result.length<=250000?result:null;
 },
 conflict(base,remote,local){const b=drawingValues(base),r=drawingValues(remote),l=drawingValues(local),same=(a,z)=>JSON.stringify(a)===JSON.stringify(z);for(const [id,v] of b)if(!same(v,r.get(id))&&!same(v,l.get(id))&&!same(r.get(id),l.get(id)))return true;return false;}
};
const inlinePattern=/(!\[[^\]\n]*\]\(\/api\/photos\/[a-f0-9-]{36}\)|\x60+[^\x60\n]+\x60+|\*\*[^*\n]+\*\*|__[^_\n]+__|~~[^~\n]+~~|\*[^*\n]+\*|_[^_\n]+_|\[[^\]\n]+\]\([^\)\n]+\))/g;
function renderInline(parent,content,onLink){
 let start=0;
 for(const m of content.matchAll(inlinePattern)){
  parent.append(document.createTextNode(content.slice(start,m.index)));const raw=m[0];let n;
  if(raw.startsWith("![")){
   const split=raw.indexOf("](");n=el("img","note-photo");n.src=raw.slice(split+2,-1);n.alt=raw.slice(2,split);n.dataset.photoSource=raw;n.contentEditable="false";n.title="Long press or right-click to remove photo";
   let timer;const remove=()=>{if(parent.isContentEditable&&n.isConnected&&confirm("Remove this photo from the note?")){n.remove();parent.dispatchEvent(new Event("input",{bubbles:true}));}};
   n.oncontextmenu=e=>{e.preventDefault();clearTimeout(timer);remove();};n.onpointerdown=()=>{timer=setTimeout(remove,650);};n.onpointerup=n.onpointercancel=n.onpointerleave=()=>clearTimeout(timer);
  }else if(raw[0]==="["){
   const split=raw.indexOf("]("),destination=raw.slice(split+2,-1),internal=destination.match(/^\/note\/([a-f0-9-]{36})$/i);
   n=el("a","rich-link",raw.slice(1,split));n.dataset.open="[";n.dataset.close="]("+destination+")";
   if(internal){n.href="#note-"+internal[1];n.onclick=e=>{e.preventDefault();onLink(internal[1]);};}
   else if(/^https?:\/\//i.test(destination)){n.href=destination;n.target="_blank";n.rel="noopener noreferrer";n.onclick=e=>{if(!e.ctrlKey&&!e.metaKey)e.preventDefault();};}
  }else{
   const marker=raw.match(/^(\*\*|__|~~|\*|_|\x60+)/)[0];
   if(!raw.endsWith(marker)||raw.length<=marker.length*2){parent.append(document.createTextNode(raw));start=m.index+raw.length;continue;}
   n=el(marker[0]===tick?"code":marker==="~~"?"s":marker.length===2?"strong":"em",null,raw.slice(marker.length,-marker.length));n.dataset.open=marker;n.dataset.close=marker;
  }parent.append(n);start=m.index+raw.length;
 }parent.append(document.createTextNode(content.slice(start)));
}
function serialize(node){
 if(node.nodeType===Node.TEXT_NODE)return node.textContent.replace(/\u200b/g,"").replace(/\u00a0/g," ");
 if(![Node.ELEMENT_NODE,Node.DOCUMENT_FRAGMENT_NODE].includes(node.nodeType)||node.nodeName==="BR")return "";
 if(node.dataset?.photoSource)return node.dataset.photoSource;const text=Array.from(node.childNodes).map(serialize).join(""),implicit={B:"**",STRONG:"**",I:"_",EM:"_",S:"~~",STRIKE:"~~",CODE:tick};
 const open=node.dataset?.open??implicit[node.nodeName]??"",close=node.dataset?.close??open;
 if(open&&close&&text){if(!["CODE","A"].includes(node.nodeName)){const begin=text.match(/^\s*/)[0],end=text.match(/\s*$/)[0],middle=text.slice(begin.length,text.length-end.length);return middle?begin+open+middle+close+end:text;}return open+text+close;}return text;
}
function rangeIn(host){const s=getSelection();if(!s?.rangeCount)return null;const r=s.getRangeAt(0);return host.contains(r.startContainer)&&host.contains(r.endContainer)?r:null;}
function focus(host,start=false){if(!host)return;host.focus();const r=document.createRange();r.selectNodeContents(host);r.collapse(start);const s=getSelection();s.removeAllRanges();s.addRange(r);}
function caret(host){const r=rangeIn(host);if(!r)return null;const pre=r.cloneRange();pre.selectNodeContents(host);pre.setEnd(r.startContainer,r.startOffset);return pre.toString().length;}
function focusAt(host,offset){host.focus();const walk=document.createTreeWalker(host,NodeFilter.SHOW_TEXT);let n;while(n=walk.nextNode()){if(offset<=n.length){const r=document.createRange();r.setStart(n,offset);r.collapse(true);getSelection().removeAllRanges();getSelection().addRange(r);return;}offset-=n.length;}focus(host);}
function split(host){const range=rangeIn(host);if(!range)return null;const l=range.cloneRange(),r=range.cloneRange();l.selectNodeContents(host);l.setEnd(range.startContainer,range.startOffset);r.selectNodeContents(host);r.setStart(range.endContainer,range.endOffset);return [serialize(l.cloneContents()),serialize(r.cloneContents())];}
function nextPrefix(prefix){if(/\[[ xX]\] $/.test(prefix))return prefix.replace(/\[[ xX]\] $/,"[ ] ");const m=prefix.match(/^(\s*)(\d+)([.)] )$/);if(m)return m[1]+(Number(m[2])+1)+m[3];return /^\s*[-+*] $|^\s*> $/.test(prefix)?prefix:"";}
class RichEditor{
 constructor(root,onChange,onLink,onError,onDrawing){Object.assign(this,{root,onChange,onLink,onError,onDrawing,blocks:[],active:null,enabled:true,value:""});for(const type of ["focusin","pointerdown"])root.addEventListener(type,e=>{const block=e.target.closest("[data-block]");if(block)this.active=block;});}
 source(){return this.blocks.map(b=>b.raw).join("\n");}
 commit(){const value=this.source();if(value.length>250000){this.onError("Note is too long. The last edit was not applied.");this.set(this.value,true);return false;}this.value=value;this.onChange(value);return true;}
 set(value,force=false){if(!force&&value===this.value)return;const old=this.active?Array.from(this.root.children).indexOf(this.active):-1,h=this.active?.querySelector(".line-text"),offset=h&&document.activeElement===h?caret(h):null;const active=document.activeElement,fields=this.active?.querySelectorAll("input,textarea"),fi=fields?Array.from(fields).indexOf(active):-1,pos=fi>=0?active.selectionStart:null;this.value=value;this.blocks=parse(value);this.render();if(offset!==null&&old>=0){const t=this.root.children[Math.min(old,this.blocks.length-1)]?.querySelector(".line-text");if(t)focusAt(t,offset);}else if(fi>=0&&old>=0){const t=this.root.children[old]?.querySelectorAll("input,textarea")[fi];if(t){t.focus();try{t.setSelectionRange(pos,pos);}catch(_){}}}}
 clear(){this.active=null;this.value="";this.blocks=[];this.root.replaceChildren();}
 render(){this.root.replaceChildren(...this.blocks.map(b=>this.view(b)));this.active=null;this.setEnabled(this.enabled);}
 setEnabled(enabled){this.enabled=enabled;this.root.setAttribute("aria-disabled",String(!enabled));this.root.querySelectorAll(".line-text").forEach(n=>{if(n.contentEditable!==String(enabled))n.contentEditable=String(enabled);});this.root.querySelectorAll("button,input,textarea").forEach(n=>n.disabled=!enabled);}
 index(b){return this.blocks.indexOf(b);}
 activeBlock(){return this.blocks[this.active?Array.from(this.root.children).indexOf(this.active):-1]||this.blocks.at(-1);}
 drawingOffset(){const i=this.index(this.activeBlock());return i<0?this.value.length:this.blocks.slice(0,i).reduce((n,b)=>n+b.raw.length+1,0)+this.blocks[i].raw.length;}

 replace(b,replacements,fi=0,start=false){const i=this.index(b);if(i<0)return;this.blocks.splice(i,1,...replacements);this.root.children[i].replaceWith(...replacements.map(x=>this.view(x)));if(!this.blocks.length){this.blocks=[line("")];this.root.append(this.view(this.blocks[0]));}this.commit();this.setEnabled(this.enabled);this.active=this.root.children[Math.min(i+fi,this.blocks.length-1)];const h=this.active?.querySelector(".line-text");if(h)focus(h,start);else this.active?.querySelector("textarea,input")?.focus();}
 appendAfter(b,replacements){const i=b?this.index(b)+1:this.blocks.length,next=this.root.children[i];this.blocks.splice(i,0,...replacements);const nodes=replacements.map(x=>this.view(x));nodes.forEach(n=>this.root.insertBefore(n,next||null));this.commit();this.setEnabled(this.enabled);this.active=nodes.at(-1);const h=this.active?.querySelector(".line-text");if(h)focus(h);else this.active?.querySelector("textarea,input")?.focus();}
 view(b){const w=b.kind==="line"?this.lineView(b):b.kind==="photo"?this.photoView(b):b.kind==="code"?this.codeView(b):b.kind==="drawing"?this.drawingView(b):this.tableView(b);w.dataset.block=b.kind;return w;}
 lineView(b){
  const row=el("div","rich-line"),host=el("div","line-text"),p=b.prefix,h=p.match(/^ {0,3}(#{1,6}) /);
  if(h)row.classList.add("heading","h"+h[1].length);
  else if(/\[[ xX]\] $/.test(p)){const box=el("input");box.type="checkbox";box.checked=/\[[xX]\]/.test(p);box.setAttribute("aria-label","Complete task");box.onchange=()=>{b.prefix=b.prefix.replace(/\[[ xX]\]/,box.checked?"[x]":"[ ]");b.raw=b.prefix+b.text;this.commit();};row.append(box);}
  else if(/^\s*[-+*] $|^\s*\d+[.)] $/.test(p))row.append(el("span","list-marker",/\d/.test(p)?p.trim():"•"));
  else if(/^\s*> $/.test(p))row.classList.add("quote");
  if(p&&!h)row.style.paddingInlineStart=Math.min(100,p.match(/^\s*/)[0].length*6)+"px";
  host.contentEditable=String(this.enabled);host.setAttribute("role","textbox");host.setAttribute("aria-label","Note paragraph");host.spellcheck=true;renderInline(host,b.text,this.onLink);row.append(host);
  const changed=()=>{b.text=serialize(host);b.raw=b.prefix+b.text;this.commit();};
  host.oninput=e=>{changed();if(!e.isComposing&&!host.querySelector("strong,em,s,code,a,img")&&[...b.text.matchAll(inlinePattern)].length){host.replaceChildren();renderInline(host,b.text,this.onLink);focus(host);}};
  host.oncompositionend=changed;
  const enter=()=>{const parts=split(host);if(!parts)return;const [a,z]=parts;if(!a&&!z&&b.prefix){this.replace(b,[line("")]);return;}this.replace(b,[line(b.prefix+a),line(nextPrefix(b.prefix)+z)],1,true);};
  const shortcut=()=>{const raw=host.textContent.replace(/\u200b/g,"");if(caret(host)!==raw.length)return false;if(/^\s*[-+*] $/.test(b.prefix)&&/^\[[ xX]\]$/.test(raw)){this.replace(b,[line(b.prefix+raw+" ")]);return true;}if(b.prefix)return false;if(/^(#{1,6}|[-+*]|\d+[.)]|>|[-+*] \[[ xX]\])$/.test(raw)){this.replace(b,[line(raw+" ")]);return true;}if(raw===fence3){const i=this.index(b);this.replace(b,[{kind:"code",code:"",language:"",fence:fence3,raw:fence3+"\n\n"+fence3},line("")]);this.root.children[i].querySelector("textarea").focus();return true;}const pair=(raw==="**"||raw==="__")?"bold":raw==="_"?"italic":raw==="~~"?"strike":raw===tick?"code":null;if(pair){this.replace(b,[line("")]);this.format(pair);return true;}return false;};
  host.onbeforeinput=e=>{if(e.isComposing)return;if(e.inputType==="insertParagraph"||e.inputType==="insertLineBreak"){e.preventDefault();enter();}else if(e.inputType==="insertText"&&e.data===" "&&shortcut())e.preventDefault();else if(e.inputType==="deleteContentBackward"&&!host.textContent.replace(/\u200b/g,"")&&b.prefix){e.preventDefault();this.replace(b,[line("")]);}};
  host.onkeydown=e=>{if(e.isComposing)return;if((e.ctrlKey||e.metaKey)&&["b","i"].includes(e.key.toLowerCase())){e.preventDefault();this.format(e.key.toLowerCase()==="b"?"bold":"italic");}if(e.key==="Enter"){e.preventDefault();enter();}if(e.key==="Backspace"&&!host.textContent.replace(/\u200b/g,"")){if(b.prefix){e.preventDefault();this.replace(b,[line("")]);}else if(this.index(b)>0){e.preventDefault();const i=this.index(b),prev=this.root.children[i-1];this.blocks.splice(i,1);row.remove();this.commit();this.active=prev;focus(prev.querySelector(".line-text"));prev.querySelector("textarea")?.focus();}}if(e.key==="ArrowUp"||e.key==="ArrowDown"){const at=caret(host);if(e.key==="ArrowUp"&&at===0||e.key==="ArrowDown"&&at===host.textContent.length){const sibling=e.key==="ArrowUp"?row.previousElementSibling:row.nextElementSibling,t=sibling?.querySelector(".line-text");if(t){e.preventDefault();focus(t,e.key==="ArrowDown");}}}};
  host.ondrop=e=>e.preventDefault();host.onpaste=e=>{e.preventDefault();const pasted=e.clipboardData.getData("text/plain").replace(/\r\n/g,"\n"),parts=split(host);if(!parts)return;const [a,z]=parts,blocks=parse(b.prefix+a+pasted+z);this.replace(b,blocks,blocks.length-1);};
  return row;
 }
 photoView(b){const wrap=el("figure","photo-card"),image=el("img","note-photo");image.src=b.src;image.alt=b.alt||"Photo";wrap.append(image);const remove=()=>{if(this.enabled&&confirm("Remove this photo from the note?"))this.replace(b,[line("")]);};wrap.append(button("Remove",remove,"Remove photo"));let timer;const cancel=()=>clearTimeout(timer);image.oncontextmenu=e=>{e.preventDefault();cancel();remove();};image.onpointerdown=()=>{timer=setTimeout(remove,650);};image.onpointerup=image.onpointercancel=image.onpointerleave=cancel;return wrap;}
 drawingView(b){
  const card=el("section","drawing-card"),bar=el("div","drawing-card-bar"),preview=el("canvas","drawing-preview");
  bar.append(el("strong",null,"Handwriting & drawing"));
  const valid=LydCanvas.preview(preview,b.code);
  if(valid){preview.setAttribute("aria-label","Drawing preview");preview.onclick=()=>{if(this.enabled)this.onDrawing(b);};bar.append(button("Edit",()=>this.onDrawing(b),"Edit drawing"));}
  bar.append(button("Remove",()=>{if(this.enabled&&confirm("Remove this drawing?")){const result=LydDrawingBlocks.replace(this.source(),b.id,b.code,null);if(result===null){this.onError("This drawing changed or has a duplicate ID. Use Markdown mode to resolve it.");return;}this.set(result,true);this.commit();}},"Remove drawing"));
  card.append(bar,valid?preview:el("p","muted","This drawing cannot be read. Its data is preserved."));return card;
 }
 codeView(b){const card=el("section","code-card"),bar=el("div","code-card-toolbar"),label=el("label",null,"Language"),lang=el("input"),input=el("textarea","code-input");lang.value=b.language;lang.placeholder="Plain text";lang.maxLength=40;label.append(lang);input.value=b.code;input.rows=Math.min(25,Math.max(3,b.code.split("\n").length));input.spellcheck=false;input.setAttribute("aria-label","Code block");const update=()=>{b.code=input.value;b.language=lang.value.replace(/[\x60\r\n]/g,"");let size=3;for(const m of b.code.matchAll(new RegExp(b.fence[0]+"+","g")))size=Math.max(size,m[0].length+1);b.fence=b.fence[0].repeat(Math.max(size,b.fence.length));b.raw=b.fence+b.language+"\n"+b.code+"\n"+b.fence;this.commit();};input.oninput=lang.oninput=update;let indent=2;const spaces=el("select");spaces.setAttribute("aria-label","Indentation spaces");for(const n of [2,4,8])spaces.add(new Option(n+" spaces",String(n)));spaces.onchange=()=>{indent=Number(spaces.value);input.style.tabSize=String(indent);};input.onkeydown=e=>{if(e.key==="Tab"){e.preventDefault();input.setRangeText(" ".repeat(indent),input.selectionStart,input.selectionEnd,"end");update();}else if(e.key==="Enter"&&!e.isComposing){e.preventDefault();const before=input.value.slice(0,input.selectionStart),current=before.slice(before.lastIndexOf("\n")+1),padding=current.match(/^\s*/)[0];input.setRangeText("\n"+padding,input.selectionStart,input.selectionEnd,"end");update();}};const copy=button("Copy code",async()=>{try{await navigator.clipboard.writeText(input.value);copy.textContent="Copied";setTimeout(()=>copy.textContent="Copy code",1400);}catch(_){input.focus();input.select();document.execCommand("copy");}});bar.append(label,spaces,copy,button("Exit block",()=>this.appendAfter(b,[line("")])));card.append(input,bar);return card;}
 tableView(b){
  const wrap=el("section","table-card"),bar=el("div","table-toolbar"),scroll=el("div","table-scroll"),table=el("table"),cols=el("colgroup");
  const width=i=>{const n=b.seps[i].replace(/:/g,"").length;return n<=3?120:Math.min(480,Math.max(80,n*10));};
  const redraw=()=>{b.raw=tableSource(b);const i=this.index(b),n=this.view(b);this.root.children[i].replaceWith(n);this.active=n;this.commit();};
  bar.append(button("+ Row",()=>{b.rows.push(b.rows[0].map(()=>""));redraw();}),button("+ Column",()=>{b.rows.forEach(r=>r.push(""));b.seps.push("---");redraw();}));
  const colNodes=b.seps.map((_,i)=>{const c=el("col");c.style.width=width(i)+"px";cols.append(c);return c;});table.append(cols);const tb=el("tbody");
  b.rows.forEach((r,ri)=>{const tr=el("tr");r.forEach((v,ci)=>{const cell=el(ri===0?"th":"td"),input=el("input");input.value=v;input.setAttribute("aria-label","Row "+(ri+1)+", column "+(ci+1));input.oninput=()=>{r[ci]=input.value;b.raw=tableSource(b);this.commit();};cell.append(input);if(!ri){const handle=button("",()=>{},"Drag to resize column");handle.className="resize-handle";handle.setAttribute("aria-label","Resize column "+(ci+1));let start,original,next,active=null;const apply=n=>{const sep=b.seps[ci];b.seps[ci]=(sep.startsWith(":")?":":"")+"-".repeat(n/10)+(sep.endsWith(":")?":":"");colNodes[ci].style.width=n+"px";b.raw=tableSource(b);this.commit();};handle.onpointerdown=e=>{if(!this.enabled)return;e.preventDefault();handle.setPointerCapture(e.pointerId);active=e.pointerId;start=e.clientX;original=width(ci);next=original;};handle.onpointermove=e=>{if(e.pointerId!==active)return;next=Math.min(480,Math.max(80,Math.round((original+e.clientX-start)/10)*10));colNodes[ci].style.width=next+"px";};handle.onpointerup=handle.onpointercancel=e=>{if(e.pointerId!==active)return;active=null;apply(next);};handle.onkeydown=e=>{if(!["ArrowLeft","ArrowRight"].includes(e.key))return;e.preventDefault();apply(Math.min(480,Math.max(80,width(ci)+(e.key==="ArrowLeft"?-10:10))));};cell.append(handle);}tr.append(cell);});tb.append(tr);});table.append(tb);scroll.append(table);wrap.append(bar,scroll);return wrap;
 }
 insertMarkdown(md){const b=this.activeBlock();if(!b){this.set(md,true);this.commit();return;}const host=this.root.children[this.index(b)]?.querySelector(".line-text"),parts=host&&split(host);if(b.kind==="line"&&parts){const blocks=parse(b.prefix+parts[0]+md+parts[1]);this.replace(b,blocks,blocks.length-1);}else if(b.kind==="line"&&!b.raw){const blocks=parse(md);this.replace(b,blocks,blocks.length-1);}else this.appendAfter(b,parse(md));}
 format(key){if(!this.enabled)return;const b=this.activeBlock();if(!b)return;if(key==="table"){this.insertMarkdown("\n| Column 1 | Column 2 |\n| --- | --- |\n|  |  |\n");return;}if(key==="codeblock"){const i=this.index(b);this.insertMarkdown("\n"+fence3+"\n\n"+fence3+"\n");Array.from(this.root.children).slice(i).find(n=>n.dataset.block==="code")?.querySelector("textarea")?.focus();return;}if(b.kind!=="line"){this.appendAfter(b,[line("")]);this.format(key);return;}const host=this.root.children[this.index(b)].querySelector(".line-text"),prefixes={list:"- ",number:"1. ",task:"- [ ] ",quote:"> ",paragraph:""};for(let n=1;n<=6;n++)prefixes["h"+n]="#".repeat(n)+" ";if(Object.hasOwn(prefixes,key)){this.replace(b,[line(prefixes[key]+b.text)]);return;}const markers={bold:["strong","**"],italic:["em","_"],strike:["s","~~"],code:["code",tick]};if(!markers[key])return;let range=rangeIn(host);if(!range){focus(host);range=rangeIn(host);}const [tag,marker]=markers[key],wrapper=el(tag);wrapper.dataset.open=marker;wrapper.dataset.close=marker;wrapper.textContent=range.toString()||"\u200b";range.deleteContents();range.insertNode(wrapper);const r=document.createRange();r.selectNodeContents(wrapper);r.collapse(false);host.focus();getSelection().removeAllRanges();getSelection().addRange(r);b.text=serialize(host);b.raw=b.prefix+b.text;this.commit();}
}
window.LydRichEditor=RichEditor;
})();
