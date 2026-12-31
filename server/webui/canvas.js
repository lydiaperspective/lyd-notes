"use strict";
(function(){
const $=id=>document.getElementById(id),clamp=(v,a,b)=>Math.max(a,Math.min(b,v)),hex=c=>"#"+(c&0xffffff).toString(16).padStart(6,"0"),argb=s=>(0xff000000|parseInt(s.slice(1),16));
const oldPaper=()=>({color:argb("#fdfdf9"),pattern:"none",spacing:48,patternColor:argb("#68766e"),patternOpacity:.22});
const freshPaper=()=>matchMedia("(prefers-color-scheme: dark)").matches?{...oldPaper(),color:argb("#202925"),pattern:"grid",patternColor:argb("#d0ddd5"),patternOpacity:.18}:{...oldPaper(),pattern:"grid"};
const distance=(p,a,b)=>{const dx=b[0]-a[0],dy=b[1]-a[1],l=dx*dx+dy*dy,t=l?clamp(((p[0]-a[0])*dx+(p[1]-a[1])*dy)/l,0,1):0;return Math.hypot(p[0]-a[0]-t*dx,p[1]-a[1]-t*dy);};
function hit(s,p,radius){const a=s.points[0],b=s.points.at(-1);let pts=s.points;const reach=radius+(s.width??3)*Math.max(1,...(s.pressures||[]))/2;if(s.tool==="rectangle")pts=[a,[b[0],a[1]],b,[a[0],b[1]],a];else if(s.tool==="ellipse")pts=Array.from({length:49},(_,i)=>{const t=i*Math.PI/24;return [(a[0]+b[0])/2+Math.abs(b[0]-a[0])/2*Math.cos(t),(a[1]+b[1])/2+Math.abs(b[1]-a[1])/2*Math.sin(t)];});return pts.length===1?distance(p,pts[0],pts[0])<=reach:pts.slice(1).some((q,i)=>distance(p,pts[i],q)<=reach);}
function readDocument(body){
 const doc=body?JSON.parse(body):{strokes:[],paper:freshPaper()},between=(v,a,b)=>typeof v==="number"&&Number.isFinite(v)&&v>=a&&v<=b,integer=v=>Number.isInteger(v)&&between(v,-2147483648,2147483647);
 if(!Array.isArray(doc?.strokes)||doc.strokes.length>5000)throw Error("Invalid drawing");
 const paper={...oldPaper(),...doc.paper};
 if(!["none","lines","dots","grid"].includes(paper.pattern)||!integer(paper.color)||!integer(paper.patternColor)||!between(paper.spacing,12,200)||!between(paper.patternOpacity,0,1))throw Error("Invalid paper");
 for(const s of doc.strokes){
  if(!s||!["pen","line","rectangle","ellipse"].includes(s.tool)||!integer(s.color)||!between(s.width??3,.5,80)||!between(s.opacity??1,.05,1)||!Array.isArray(s.points)||!s.points.length||s.points.length>4000||!s.points.every(p=>Array.isArray(p)&&p.length===2&&p.every(v=>between(v,-1e6,1e6))))throw Error("Invalid stroke");
  if(s.pressures!==undefined&&(!Array.isArray(s.pressures)||s.pressures.length!==s.points.length||!s.pressures.every(v=>between(v,.1,2))))throw Error("Invalid pressure");
 }
 return {strokes:doc.strokes,paper};
}
function bounds(strokes){
 let minX=Infinity,minY=Infinity,maxX=-Infinity,maxY=-Infinity;
 for(const s of strokes)for(const p of s.points){minX=Math.min(minX,p[0]);maxX=Math.max(maxX,p[0]);minY=Math.min(minY,p[1]);maxY=Math.max(maxY,p[1]);}
 return {minX,minY,maxX,maxY,empty:!Number.isFinite(minX)};
}
window.LydCanvas=class {
 constructor(canvas,onChange,onError){
  Object.assign(this,{canvas,ctx:canvas.getContext("2d"),onChange,onError,strokes:[],paper:oldPaper(),points:new Map(),enabled:true,valid:true,undo:[],redo:[],erased:new Set(),focused:false,collapsed:false});this.reset();new ResizeObserver(()=>this.draw()).observe(canvas);
  $("canvas-fullscreen").onclick=()=>this.focus(!this.focused,true);
  $("canvas-collapse").onclick=()=>this.collapse(true);$("canvas-expand-tools").onclick=()=>this.collapse(false);$("canvas-side").onclick=()=>$("canvas-workspace").classList.toggle("right-rail");
  document.addEventListener("fullscreenchange",()=>{if(this.focused&&this.nativeFullscreen&&!document.fullscreenElement){this.nativeFullscreen=false;this.focus(false);}});
  document.addEventListener("keydown",e=>{if(e.key==="Escape"&&this.focused&&!document.fullscreenElement)this.focus(false);});
  new MutationObserver(()=>{$("canvas-state").textContent=$("save-state").textContent;}).observe($("save-state"),{childList:true,characterData:true,subtree:true});
  $("canvas-tool").onchange=()=>{if($("canvas-tool").value==="marker"){$("canvas-width").value="18";$("canvas-opacity").value=".35";}else if($("canvas-tool").value==="pen"){$("canvas-width").value="3";$("canvas-opacity").value="1";}};
  for(const id of ["canvas-pattern","canvas-paper","canvas-grid-color","canvas-spacing","canvas-grid-opacity"])$(id).onchange=()=>this.commit(this.strokes,{color:argb($("canvas-paper").value),pattern:$("canvas-pattern").value,spacing:Number($("canvas-spacing").value),patternColor:argb($("canvas-grid-color").value),patternOpacity:Number($("canvas-grid-opacity").value)});
  const position=e=>{const r=canvas.getBoundingClientRect();return [e.clientX-r.left,e.clientY-r.top];};
  const pressure=e=>clamp(.35+(Number.isFinite(e.pressure)?e.pressure:.5)*.85,.1,2);
  canvas.onpointerdown=e=>{
   if(!this.enabled||!this.valid)return;canvas.setPointerCapture(e.pointerId);const p=position(e);this.points.set(e.pointerId,p);
   if(this.points.size===1){
    const tool=e.pointerType==="pen"&&e.button===5?"eraser":$("canvas-tool").value,draw=tool!=="pan"&&(e.pointerType!=="touch"||$("finger-draw").checked);
    if(draw&&tool==="eraser"){this.erasing=e.pointerId;this.eraseAt(this.world(p));}
    else if(draw){this.current={tool:tool==="marker"?"pen":tool,color:argb($("canvas-color").value),points:[this.world(p)],width:Number($("canvas-width").value),opacity:Number($("canvas-opacity").value)};if(tool==="pen"&&e.pointerType==="pen"&&$("canvas-pressure").checked)this.current.pressures=[pressure(e)];this.drawing=e.pointerId;}
   }else{this.current=null;this.drawing=null;this.erasing=null;this.erased.clear();}
   this.draw();
  };
  canvas.onpointermove=e=>{
   if(!this.points.has(e.pointerId)||!this.enabled||!this.valid)return;const p=position(e),old=this.points.get(e.pointerId),before=[...this.points.values()];this.points.set(e.pointerId,p);const after=[...this.points.values()];
   if(after.length>=2){
    const mid=q=>[(q[0][0]+q[1][0])/2,(q[0][1]+q[1][1])/2],a=mid(before),b=mid(after),base=this.world(a),angle=q=>Math.atan2(q[1][1]-q[0][1],q[1][0]-q[0][0]),dist=q=>Math.hypot(q[1][0]-q[0][0],q[1][1]-q[0][1]);this.zoom=clamp(this.zoom*dist(after)/Math.max(1,dist(before)),.15,8);this.rotation+=angle(after)-angle(before);const pt=this.transform(base,false);this.pan=[b[0]-pt[0],b[1]-pt[1]];
   }else if(this.erasing===e.pointerId){
    const a=this.world(old),b=this.world(p),n=clamp(Math.ceil(Math.hypot(b[0]-a[0],b[1]-a[1])*this.zoom/8),1,32);for(let i=1;i<=n;i++)this.eraseAt([a[0]+(b[0]-a[0])*i/n,a[1]+(b[1]-a[1])*i/n]);
   }else if(this.current&&this.drawing===e.pointerId){
    const pt=this.world(p),v=this.current.points;if(this.current.tool==="pen"){if(v.length<4000&&Math.hypot(pt[0]-v.at(-1)[0],pt[1]-v.at(-1)[1])>=.8/this.zoom){v.push(pt);if(this.current.pressures)this.current.pressures.push(pressure(e));}}else this.current.points=[v[0],pt];
   }else{this.pan[0]+=p[0]-old[0];this.pan[1]+=p[1]-old[1];}
   this.draw();
  };
  const finish=e=>{
   if(!this.points.delete(e.pointerId))return;
   if(this.current&&this.drawing===e.pointerId){const stroke=this.current;this.current=null;this.drawing=null;if(e.type!=="pointercancel"&&stroke.points.every(p=>p.every(v=>Number.isFinite(v)&&Math.abs(v)<=1e6)))this.commit([...this.strokes,stroke],this.paper);}
   if(this.erasing===e.pointerId){const indexes=this.erased;this.erased=new Set();this.erasing=null;if(e.type!=="pointercancel"&&indexes.size)this.commit(this.strokes.filter((_,i)=>!indexes.has(i)),this.paper);}
   this.draw();
  };canvas.onpointerup=canvas.onpointercancel=finish;canvas.onlostpointercapture=e=>{if(this.points.has(e.pointerId))finish({pointerId:e.pointerId,type:"pointercancel"});};
  canvas.onwheel=e=>{e.preventDefault();const p=position(e),anchor=this.world(p);this.zoom=clamp(this.zoom*Math.exp(-e.deltaY*.001),.15,8);const t=this.transform(anchor,false);this.pan=[p[0]-t[0],p[1]-t[1]];this.draw();};
  $("undo-stroke").onclick=()=>{const target=this.undo.at(-1);if(target){const current=this.snapshot();if(this.commit(target.strokes,target.paper,false)){this.undo.pop();this.redo.push(current);this.updateControls();}}};
  $("redo-stroke").onclick=()=>{const target=this.redo.at(-1);if(target){const current=this.snapshot();if(this.commit(target.strokes,target.paper,false)){this.redo.pop();this.undo.push(current);this.updateControls();}}};
  $("reset-canvas").onclick=()=>this.reset();$("fit-canvas").onclick=()=>this.fit();
 }
 focus(active,request=false){
  this.focused=active;document.body.classList.toggle("canvas-focus",active);$("canvas-fullscreen").textContent=active?"⛶ Exit full screen":"⛶ Full screen";
  if(active&&request&&document.documentElement.requestFullscreen){document.documentElement.requestFullscreen().then(()=>{if(this.focused)this.nativeFullscreen=true;else if(document.fullscreenElement)document.exitFullscreen().catch(()=>{});}).catch(()=>{});}
  else if(!active&&this.nativeFullscreen){this.nativeFullscreen=false;if(document.fullscreenElement)document.exitFullscreen().catch(()=>{});}
  requestAnimationFrame(()=>this.draw());
 }
 collapse(value){this.collapsed=value;$("canvas-rail").hidden=value;$("canvas-expand-tools").hidden=!value;requestAnimationFrame(()=>this.draw());}
 updateControls(){const disabled=!this.enabled||!this.valid;for(const id of ["canvas-tool","canvas-color","canvas-width","canvas-opacity","canvas-pressure","finger-draw","canvas-pattern","canvas-paper","canvas-grid-color","canvas-spacing","canvas-grid-opacity","fit-canvas","reset-canvas"])$(id).disabled=disabled;$("undo-stroke").disabled=disabled||!this.undo.length;$("redo-stroke").disabled=disabled||!this.redo.length;}
 paperControls(){const p=this.paper;$("canvas-paper").value=hex(p.color);$("canvas-pattern").value=p.pattern;$("canvas-spacing").value=p.spacing;$("canvas-grid-color").value=hex(p.patternColor);$("canvas-grid-opacity").value=p.patternOpacity;}
 reset(){this.pan=[0,0];this.rotation=0;this.zoom=1;this.current=null;this.drawing=null;this.erasing=null;this.erased.clear();this.points.clear();this.draw();}
 fit(){const pts=this.strokes.flatMap(s=>s.points);if(!pts.length){this.reset();return;}let minX=Infinity,maxX=-Infinity,minY=Infinity,maxY=-Infinity;for(const p of pts){minX=Math.min(minX,p[0]);maxX=Math.max(maxX,p[0]);minY=Math.min(minY,p[1]);maxY=Math.max(maxY,p[1]);}const box=this.canvas.getBoundingClientRect();this.rotation=0;this.zoom=clamp(Math.min(Math.max(1,box.width-64)/Math.max(40,maxX-minX),Math.max(1,box.height-64)/Math.max(40,maxY-minY)),.15,8);this.pan=[box.width/2-(minX+maxX)/2*this.zoom,box.height/2-(minY+maxY)/2*this.zoom];this.draw();}
 set(body){
  try{const doc=readDocument(body);this.strokes=doc.strokes;this.paper=doc.paper;this.valid=true;this.undo=[];this.redo=[];this.paperControls();if(!this.strokes.length)$("canvas-color").value=(this.paper.color&0xffffff)<0x808080?"#f3f4ee":"#202124";}
  catch(_){this.strokes=[];this.valid=false;this.onError("Invalid canvas; editing disabled to preserve the original.");}
  this.reset();this.updateControls();
 }
 clear(){this.strokes=[];this.valid=true;this.paper=oldPaper();this.undo=[];this.redo=[];this.reset();}
 transform(p,pan=true){const x=p[0]*this.zoom,y=p[1]*this.zoom,c=Math.cos(this.rotation),s=Math.sin(this.rotation);return [x*c-y*s+(pan?this.pan[0]:0),x*s+y*c+(pan?this.pan[1]:0)];}
 world(p){const x=(p[0]-this.pan[0])/this.zoom,y=(p[1]-this.pan[1])/this.zoom,c=Math.cos(this.rotation),s=Math.sin(this.rotation);return [x*c+y*s,-x*s+y*c];}
 eraseAt(p){this.strokes.forEach((s,i)=>{if(!this.erased.has(i)&&hit(s,p,12/this.zoom))this.erased.add(i);});}
 snapshot(){return {strokes:this.strokes,paper:this.paper};}
 commit(strokes,paper=this.paper,record=true){
  if(!this.enabled||!this.valid)return false;
  const value=JSON.stringify({strokes:strokes.map(s=>({...s,points:s.points.map(p=>p.map(n=>Math.round(n*10)/10)),...(s.pressures?{pressures:s.pressures.map(n=>Math.round(n*100)/100)}:{})})),paper});
  if(value.length>250000||strokes.length>5000){this.onError("Canvas is full. Undo or erase some strokes first.");return false;}
  if(record){this.undo.push(this.snapshot());if(this.undo.length>32)this.undo.shift();this.redo=[];}
  this.strokes=strokes;this.paper=paper;this.onChange(value);this.paperControls();this.updateControls();this.draw();return true;
 }
 draw(){
  const box=this.canvas.getBoundingClientRect();if(!box.width||!box.height)return;
  const dpr=Math.min(2,devicePixelRatio||1),w=Math.round(box.width*dpr),h=Math.round(box.height*dpr);if(this.canvas.width!==w||this.canvas.height!==h){this.canvas.width=w;this.canvas.height=h;}
  paint.call(this,box,dpr);
  $("canvas-zoom").textContent=Math.round(this.zoom*100)+"%";
 }
};
function paint(box,dpr){
  const c=this.ctx;c.setTransform(dpr,0,0,dpr,0,0);c.globalAlpha=1;c.fillStyle=hex(this.paper.color);c.fillRect(0,0,box.width,box.height);c.translate(...this.pan);c.rotate(this.rotation);c.scale(this.zoom,this.zoom);c.lineCap="round";c.lineJoin="round";
  if(this.paper.pattern!=="none"&&this.paper.patternOpacity>0){
   const corners=[[0,0],[box.width,0],[0,box.height],[box.width,box.height]].map(p=>this.world(p)),spacing=clamp(this.paper.spacing,12,200)*Math.max(1,Math.ceil(12/(this.paper.spacing*this.zoom))),left=Math.floor(Math.min(...corners.map(p=>p[0]))/spacing)*spacing,top=Math.floor(Math.min(...corners.map(p=>p[1]))/spacing)*spacing,right=Math.ceil(Math.max(...corners.map(p=>p[0]))/spacing)*spacing,bottom=Math.ceil(Math.max(...corners.map(p=>p[1]))/spacing)*spacing;
   const nx=Math.min(800,Math.round((right-left)/spacing)),ny=Math.min(800,Math.round((bottom-top)/spacing));c.globalAlpha=clamp(this.paper.patternOpacity,0,1);c.strokeStyle=c.fillStyle=hex(this.paper.patternColor);c.lineWidth=.8/this.zoom;
   if(this.paper.pattern==="dots"){if(nx*ny<=100000){c.beginPath();for(let i=0;i<=nx;i++)for(let j=0;j<=ny;j++){const x=left+i*spacing,y=top+j*spacing,r=1.25/this.zoom;c.moveTo(x+r,y);c.arc(x,y,r,0,Math.PI*2);}c.fill();}}
   else{c.beginPath();for(let i=0;i<=ny;i++){c.moveTo(left,top+i*spacing);c.lineTo(right,top+i*spacing);}if(this.paper.pattern==="grid")for(let i=0;i<=nx;i++){c.moveTo(left+i*spacing,top);c.lineTo(left+i*spacing,bottom);}c.stroke();}
  }
  for(const s of [...this.strokes.filter((_,i)=>!this.erased.has(i)),...(this.current?[this.current]:[])]){
   if(!s.points?.length)continue;const [x,y]=s.points[0],[u,v]=s.points.at(-1),width=clamp(s.width??3,.5,80);c.globalAlpha=clamp(s.opacity??1,.05,1)*((s.color>>>24)/255);c.lineWidth=width;c.strokeStyle=c.fillStyle=hex(s.color);c.beginPath();
   if(s.tool==="rectangle")c.rect(Math.min(x,u),Math.min(y,v),Math.abs(u-x),Math.abs(v-y));
   else if(s.tool==="ellipse")c.ellipse((x+u)/2,(y+v)/2,Math.abs(u-x)/2,Math.abs(v-y)/2,0,0,2*Math.PI);
   else if(s.points.length===1){c.arc(x,y,width*(s.pressures?.[0]??1)/2,0,2*Math.PI);c.fill();continue;}
   else if(s.pressures?.length===s.points.length&&s.tool==="pen"){for(let i=1;i<s.points.length;i++){c.lineWidth=width*(s.pressures[i-1]+s.pressures[i])/2;c.beginPath();c.moveTo(...s.points[i-1]);c.lineTo(...s.points[i]);c.stroke();}continue;}
   else{c.moveTo(x,y);for(const p of (s.tool==="line"?[s.points.at(-1)]:s.points.slice(1)))c.lineTo(...p);}
   c.stroke();
  }c.globalAlpha=1;
}
window.LydCanvas.preview=function(canvas,body){
 try{
  const doc=readDocument(body),b=bounds(doc.strokes),width=900,height=b.empty?260:clamp(Math.round((b.maxY-b.minY)/Math.max(40,b.maxX-b.minX)*width),160,550);
  canvas.width=width;canvas.height=height;
  const zoom=b.empty?1:clamp(Math.min((width-44)/Math.max(40,b.maxX-b.minX),(height-44)/Math.max(40,b.maxY-b.minY)),.001,2);
  const pan=b.empty?[0,0]:[width/2-(b.minX+b.maxX)/2*zoom,height/2-(b.minY+b.maxY)/2*zoom];
  const preview={...doc,ctx:canvas.getContext("2d"),zoom,pan,rotation:0,erased:new Set(),world(p){return [(p[0]-pan[0])/zoom,(p[1]-pan[1])/zoom];}};
  paint.call(preview,{width,height},1);return true;
 }catch(_){return false;}
};
window.LydCanvas.blank=()=>JSON.stringify({strokes:[],paper:freshPaper()});

})();
