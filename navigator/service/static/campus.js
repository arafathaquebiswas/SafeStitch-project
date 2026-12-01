"use strict";

function imagePoint(event, image) {
  const box = image.getBoundingClientRect();
  return {x: Math.round((event.clientX - box.left) * image.naturalWidth / box.width),
          y: Math.round((event.clientY - box.top) * image.naturalHeight / box.height)};
}
function markImage(frame, x, y) {
  const img = frame.querySelector("img"), dot = frame.querySelector(".map-pin");
  dot.hidden = !img.naturalWidth || x === "" || y === "";
  if (!dot.hidden) {
    dot.style.left = (100 * Number(x) / img.naturalWidth) + "%";
    dot.style.top = (100 * Number(y) / img.naturalHeight) + "%";
  }
}
for (const pin of document.querySelectorAll(".pin")) {
  const form = pin.closest("form"), select = form.elements.plan, campus = form.elements.campus;
  const panel = pin.querySelector(".pin-panel"), img = pin.querySelector("img");
  const draw = () => markImage(pin,form.elements.x.value,form.elements.y.value);
  function update(reset) {
    for (const o of select.options) o.hidden = !!o.value && !!campus && o.dataset.campus !== campus.value;
    if (select.selectedOptions[0]?.hidden) select.value = "";
    panel.hidden = !select.value;
    if (reset) form.elements.x.value = form.elements.y.value = "";
    if (select.value) img.src = "/plans/" + encodeURIComponent(select.value) + "/drawing.png";
    draw();
  }
  select.onchange = () => update(true);
  if (campus) campus.addEventListener("change", () => update(true));
  img.onload = draw;
  img.onclick = (e) => {
    const p = imagePoint(e,img);
    form.elements.x.value = p.x; form.elements.y.value = p.y; draw();
  };
  form.elements.x.oninput = form.elements.y.oninput = draw;
  update(false);
}
for (const frame of document.querySelectorAll(".saved-pin")) {
  const draw = () => markImage(frame,frame.dataset.x,frame.dataset.y);
  frame.querySelector("img").onload = draw; draw();
}

function floorEditor(editor) {
  const by = (id) => document.getElementById(id);
  const graph = JSON.parse(by("floor-data").textContent), image = by("floor-image"), canvas = by("markers");
  const ctx = canvas.getContext("2d"), form = by("map-form"), editable = editor.dataset.editable === "yes";
  let selected = null, first = null, suggestions = [], dirty = false;
  const landmark = id => graph.places.find(p => p.id === Number(id));
  const distance = (a,b) => Math.hypot(a.x-b.x,a.y-b.y);
  const key = (a,b) => Math.min(a,b) + "-" + Math.max(a,b);
  const same = (edge,a,b) => key(edge.a,edge.b) === key(a,b);
  const say = text => { if (editable) by("map-feedback").textContent = text; };
  function paint() {
    canvas.width = graph.width; canvas.height = graph.height;
    const unit = graph.width / Math.max(1,canvas.clientWidth);
    function line(edge,color,dashed) {
      const a=landmark(edge.a), b=landmark(edge.b);
      if (!a || !b) return;
      ctx.strokeStyle = color; ctx.lineWidth = 3*unit; ctx.setLineDash(dashed?[6*unit,4*unit]:[]);
      ctx.beginPath();ctx.moveTo(a.point.x,a.point.y);ctx.lineTo(b.point.x,b.point.y);ctx.stroke();
    }
    graph.corridors.forEach(e => line(e,"#176b54",false));
    suggestions.forEach(e => line(e,"#ad6500",true));
    ctx.setLineDash([]);
    for (const p of graph.places) {
      ctx.beginPath();ctx.arc(p.point.x,p.point.y,(p.id===selected||p.id===first?7:5)*unit,0,2*Math.PI);
      ctx.fillStyle = p.id===selected||p.id===first?"#244f95":(p.kind==="Landmark"?"#176b54":"#963b2e");ctx.fill();
      ctx.strokeStyle="white";ctx.lineWidth=1.5*unit;ctx.stroke();
      if (p.id===selected || p.kind!=="Landmark") {
        ctx.font=(13*unit)+"px sans-serif";ctx.lineWidth=3*unit;
        ctx.strokeText(p.name,p.point.x+8*unit,p.point.y);ctx.fillText(p.name,p.point.x+8*unit,p.point.y);
      }
    }
    if (editable) by("accept").hidden = by("discard").hidden = !suggestions.length;
  }
  new ResizeObserver(paint).observe(canvas.parentElement);
  image.addEventListener("load", paint);paint();
  function picks() {
    for (const [id,defaultIndex] of [["point-a",0],["point-b",1]]) {
      const sel=by(id), prev=sel.value;
      sel.replaceChildren(...graph.places.filter(p=>p.kind==="Landmark").map(p=>new Option(p.name,p.id)));
      if (prev && landmark(prev)) sel.value=prev;
      else sel.selectedIndex=Math.min(defaultIndex,sel.options.length-1);
    }
  }
  canvas.onclick = event => {
    if (!image.naturalWidth) return;
    const pos=imagePoint(event,image), radius=15*graph.width/canvas.clientWidth;
    const hit=graph.places.filter(p=>distance(p.point,pos)<=radius).sort((a,b)=>distance(a.point,pos)-distance(b.point,pos))[0];
    if (!editable) {selected=hit?.id;paint();return;}
    if (by("tool").value==="link") {
      if (!hit || hit.kind!=="Landmark") return say("Tap a walking landmark.");
      if (first===null) {first=hit.id;say("Tap the other end of the corridor.");}
      else {
        if (first!==hit.id) {
          if (suggestions.length) suggestions=suggestions.filter(e=>!same(e,first,hit.id));
          else {
            const exists=graph.corridors.some(e=>same(e,first,hit.id));
            graph.corridors=exists?graph.corridors.filter(e=>!same(e,first,hit.id)):[...graph.corridors,{a:first,b:hit.id}];
            dirty=true;
          }
        }
        first=null;say("Connection selection complete.");
      }
    } else if (hit) {
      selected=hit.id;by("marker-name").value=hit.name;by("kind").value=hit.kind;say("Selected "+hit.name);
    } else {
      if (graph.places.length>=100) return say("This floor already has 100 markers.");
      const id=Math.max(0,...graph.places.map(p=>p.id))+1;
      const name=by("marker-name").value.trim()||"Waypoint "+id;
      graph.places.push({id,name,point:pos,kind:by("kind").value});selected=id;dirty=true;
      by("marker-name").value="";picks();say("Added "+name);
    }
    paint();
  };
  if (!editable) return;
  picks();
  by("tool").onchange=()=>{first=null;paint();};
  function changeMarker(remove) {
    const p=landmark(selected);
    if (!p) return say("Select a marker on the floor first.");
    if (remove) graph.places=graph.places.filter(v=>v.id!==selected);
    else { p.name=by("marker-name").value.trim()||p.name;p.kind=by("kind").value; }
    if (remove || p.kind!=="Landmark") graph.corridors=graph.corridors.filter(e=>e.a!==selected&&e.b!==selected);
    suggestions=[];first=null;selected=null;dirty=true;picks();paint();say("Marker updated.");
  }
  by("rename").onclick=()=>changeMarker(false);by("remove").onclick=()=>changeMarker(true);
  by("suggest").onclick=()=>{
    if (!image.naturalWidth) return say("Wait for the drawing to load.");
    const c=document.createElement("canvas");c.width=graph.width;c.height=graph.height;
    const source=c.getContext("2d",{willReadFrequently:true});source.drawImage(image,0,0);
    const px=source.getImageData(0,0,c.width,c.height).data, proposed=new Map();
    function clear(a,b) {
      const n=Math.max(1,Math.ceil(Math.max(Math.abs(b.x-a.x),Math.abs(b.y-a.y))));
      for (let i=0;i<=n;i++) {
        const x=Math.round(a.x+(b.x-a.x)*i/n), y=Math.round(a.y+(b.y-a.y)*i/n);
        for (let dy=-1;dy<=1;dy++) for (let dx=-1;dx<=1;dx++) {
          const ix=Math.min(c.width-1,Math.max(0,x+dx)), iy=Math.min(c.height-1,Math.max(0,y+dy)), k=4*(iy*c.width+ix);
          if (299*px[k]+587*px[k+1]+114*px[k+2]<195000) return false;
        }
      }
      return true;
    }
    const nodes=graph.places.filter(p=>p.kind==="Landmark");
    for (const a of nodes) {
      let count=0;
      for (const b of nodes.filter(p=>p.id!==a.id).sort((u,v)=>distance(a.point,u.point)-distance(a.point,v.point))) {
        if (!clear(a.point,b.point)) continue;
        if (!graph.corridors.some(e=>same(e,a.id,b.id))) proposed.set(key(a.id,b.id),{a:a.id,b:b.id});
        if (++count===3) break;
      }
    }
    suggestions=Array.from(proposed.values());first=null;by("tool").value="link";paint();
    say(suggestions.length?suggestions.length+" proposed links. Tap both ends to omit a link before accepting.":"No clear new links found.");
  };
  by("accept").onclick=()=>{graph.corridors.push(...suggestions);suggestions=[];dirty=true;paint();say("Links accepted. Save your map changes.");};
  by("discard").onclick=()=>{suggestions=[];paint();};
  by("align-method").onchange=()=>{by("geo-inputs").hidden=by("align-method").value!=="geo";by("measured-inputs").hidden=!by("geo-inputs").hidden;};
  by("align").onclick=()=>{
    const a=landmark(by("point-a").value), b=landmark(by("point-b").value);
    if (!a||!b||a.id===b.id) return say("Choose two different landmarks.");
    const rad=Math.PI/180, geo=by("align-method").value==="geo";
    let metres=Number(by("metres").value), bearing=Number(by("bearing").value), gpsOrigin;
    if (geo) {
      const coords=(id)=>by(id).value.split(",").map(n=>n.trim()===""?NaN:Number(n));
      const u=coords("geo-a"),v=coords("geo-b");
      if (![u,v].every(p=>p.length===2&&p.every(Number.isFinite)&&Math.abs(p[0])<=90&&Math.abs(p[1])<=180)) return say("Enter two valid latitude, longitude pairs.");
      const east=6371008.8*(((v[1]-u[1]+540)%360)-180)*rad*Math.cos(u[0]*rad), north=6371008.8*(v[0]-u[0])*rad;
      metres=Math.hypot(east,north);bearing=(Math.atan2(east,north)/rad+360)%360;gpsOrigin={latitude:u[0],longitude:u[1]};
    }
    if (!Number.isFinite(metres)||metres<(geo?5:1)||metres>10000||!Number.isFinite(bearing)||bearing<0||bearing>360||(!geo&&!by("bearing").value)) return say("Check the distance and bearing.");
    graph.alignment={origin:a.point,pixelsPerMetre:distance(a.point,b.point)/metres,northAngle:Math.atan2(b.point.x-a.point.x,a.point.y-b.point.y)-bearing*rad};
    if (geo) graph.alignment.gpsOrigin=gpsOrigin;
    dirty=true;say("Alignment applied. Save your map changes.");
  };
  form.onsubmit=event=>{
    if (suggestions.length) {event.preventDefault();say("Accept or discard the proposed links before saving.");return;}
    form.elements.graph.value=JSON.stringify(graph);dirty=false;
  };
  document.querySelector('form[action^="/reviews/"]')?.addEventListener("submit",e=>{
    if (dirty || suggestions.length) {e.preventDefault();say("Save your map edits before reviewing this version.");by("map-feedback").scrollIntoView();}
  });
}
if (document.getElementById("editor")) floorEditor(document.getElementById("editor"));

// Copy a private reference. navigator.clipboard needs a secure (https) page, so fall back to a
// selected text area, and if copying is blocked, select the code so the person can copy it by hand.
for (const button of document.querySelectorAll("[data-copy-reference]")) {
  const box = button.closest(".reference"), code = box.querySelector("[data-reference]"), status = box.querySelector(".copy-status");
  const tell = text => { status.textContent = text; status.hidden = false; };
  function legacyCopy(text) {
    const area = document.createElement("textarea");
    area.value = text; area.readOnly = true; area.className = "offscreen";
    document.body.append(area); area.select();
    try { return document.execCommand("copy"); } finally { area.remove(); }
  }
  button.addEventListener("click", async () => {
    const text = code.textContent.trim();
    let copied = false;
    if (navigator.clipboard && window.isSecureContext) {
      try { await navigator.clipboard.writeText(text); copied = true; } catch { copied = false; }
    }
    if (!copied) { try { copied = legacyCopy(text); } catch { copied = false; } }
    if (copied) return tell("Reference copied. Paste it somewhere safe, such as your notes.");
    const range = document.createRange(); range.selectNodeContents(code);
    const selection = getSelection(); selection.removeAllRanges(); selection.addRange(range);
    tell("Copying is blocked here. The reference is selected so you can copy it yourself.");
  });
}
