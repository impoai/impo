"use strict"

const stageBook = () => !room || room.stagePlay
const playTurn = () => canInteract() && room.waiting === room.me
const coverAttribute = book => /^[0-9a-f]{64}$/.test(book?.coverKey) ? `data-cover="${book.coverKey}"` : ""
const jacketStyle = b => coverAttribute(b) || `style="--cover:var(--art-${esc(b.id)})"`
const coverCache = new Map(), pendingCovers = new Set(), visibleCovers = new Set()
function paintCover(target, url) {
  target.style.setProperty(target.classList.contains("art") ? "background-image" : "--cover", url)
}
function requestCovers() {
  for (const target of visibleCovers) {
    if (pendingCovers.size >= 3) break
    const key = target.dataset.cover
    if (!target.isConnected || pendingCovers.has(key) || coverCache.has(key)) continue
    pendingCovers.add(key)
    send("cover", {id:key})
  }
}
function showCover(key, data) {
  if (!pendingCovers.delete(key)) return
  const url = data ? `url("data:image/webp;base64,${data}")` : "var(--art-impo)"
  if (data) {
    coverCache.set(key, url)
    if (coverCache.size > 18) coverCache.delete(coverCache.keys().next().value)
  }
  for (const target of visibleCovers) {
    if (target.dataset.cover !== key) continue
    paintCover(target, url)
    visibleCovers.delete(target)
  }
  requestCovers()
}
const coverObserver = new IntersectionObserver(entries => {
  for (const {target, isIntersecting} of entries) {
    if (!target.isConnected) continue
    if (!isIntersecting) {
      visibleCovers.delete(target)
      target.style.removeProperty(target.classList.contains("art") ? "background-image" : "--cover")
      continue
    }
    const cached = coverCache.get(target.dataset.cover)
    if (cached) paintCover(target, cached)
    else visibleCovers.add(target)
  }
  requestCovers()
},{rootMargin:"320px"})
const actButton = (action,label,secondary=false,disabled=false) =>
  B(action,label,secondary?"secondary":"primary","",disabled || state.busy || state.loading ? "disabled" : "")
const stageTop = (label,exit,other="") => `<header class="bar">${exit==="close"?chatButton():prevBtn(exit)}<b class="cut">${label}</b>${other || '<span class="round"></span>'}</header>`
const stagePage = (top,body,foot="",cls="") => shell(top,body,foot?`<div class="padActions">${foot}</div>`:"","theatre "+cls)
const crop = {c1:["moment",790,49,43],c2:["wedding",350,50,24],c3:["moment",720,61,40],c4:["moment",460,16,20]}
function stageFace(c,size=38) {
  const part = current().id==="wedding" && crop[c.id]
  if(!part) return portrait(c.face,size,c.name)
  const [src,zoom,x,y]=part
  return `<span class="portrait" style="--sz:${size}px;background:var(--art-${src}) ${x}% ${y}%/${zoom}% auto no-repeat" aria-hidden="true"></span>`
}
function saveTicket(run) {
  const book = state.books.find(b=>b.id===run.bookId)
  const seat = book?.roles.find(c=>c.id===run.role)?.name
  const status = run.myTurn ? t("Your turn") : run.phase==="ended" ? t("Archive") : !run.role ? t("Join this play") :
    run.phase==="lobby" ? t("Lobby") : run.phase==="paused" ? t("Paused") : t("Resume")
  const stamp = run.updated ? new Date(run.updated).toLocaleString(undefined,{month:"short",day:"numeric",hour:"2-digit",minute:"2-digit"}) : ""
  return B("open:"+run.id,art(run.bookId,"ticketPic")+`<span class="ticketText"><small>${icon("book-open",14)}${esc(stamp)}</small>
    <strong>${esc(run.title)}</strong><span>${seat ? esc(seat)+" · " : ""}${run.solo?t("Play solo"):numbered(run.count)}</span>
    <b>${status}${icon("arrow-right",16)}</b></span>`,run.myTurn?"ticket due":"ticket")
}
function filterBooks() {
  const grid = stage.querySelector(".library .books")
  if (!grid) return
  const query = ui.search.trim().toLowerCase()
  let found = 0
  for (const tile of grid.children) {
    tile.hidden = !!query && !tile.dataset.search.includes(query)
    if (!tile.hidden) found++
  }
  grid.nextElementSibling.hidden = found > 0
}
function bookcase(saves=false) {
  const top = stageTop(saves?t("My stories"):t("Story library"),saves?"back":"close",
    saves?icBtn("reload","refresh-cw",t("Refresh")):icBtn("runs","history",t("My stories")))
  if(state.loading && !state.books.length) return stagePage(top,'<div class="flex center grow">'+loadMark()+'</div>')
  const runs = state.runs.filter(run=>run.role || run.phase==="lobby")
  const active = runs.filter(run=>run.phase!=="ended").sort((a,b)=>Number(!!b.myTurn)-Number(!!a.myTurn))
  const archives = runs.filter(run=>run.phase==="ended")
  const section=(title,list)=>list.length?`<div class="miniLabel">${title}</div>`+list.map(saveTicket).join(""):""
  if(saves) return stagePage(top,scroller(runs.length?section(t("In progress"),active)+section(t("Archive"),archives):
    noticeBox(t("My stories"),t("Your saved stories will appear here."),"book-open"),"library"),actButton("shelf",t("Choose a story")))
  if(!state.books.length) return stagePage(top,scroller(state.issue || state.offline ?
    noticeBox(t("Story library"),t("Could not connect to the story. Try again."),"book-open",actButton("retry",t("Retry"))) :
    noticeBox(t("Waiting for an invitation"),t("Open a story invitation in this chat."),"book-open",actButton("reload",t("Refresh")))))
  const counts = new Map()
  for (const book of state.books) for (const tag of book.tags) counts.set(tag,(counts.get(tag) || 0) + 1)
  const topics = ["", ...[...counts.keys()].sort((a,b) => counts.get(b) - counts.get(a)).slice(0,32)]
  const picks=state.books.filter(b=>!ui.filter || b.tags.includes(ui.filter))
  const more = active.length>1 ? link("runs",t("All plays (%1)",active.length)) : ""
  const recent = active[0]
  const seat = recent?.myTurn && state.books.find(b=>b.id===recent.bookId)?.roles.find(c=>c.id===recent.role)
  const label = seat ? t("Your turn · %1",seat.name) : recent?.role ? t("Continue your story") : t("Story invitation")
  const heading = recent ? `<div class="miniLabel flex"><span class="grow">${label}</span>${more}</div>` + saveTicket(recent) : ""
  const terms = b => [b.title, b.subtitle, b.summary, ...b.tags, ...b.roles.flatMap(r => [r.name,r.role])].join(" ").toLowerCase()
  const books = picks.map(b=>B("book:"+b.id,art(b.id,"bookCover",b)+`<span class="title">${esc(b.title)}</span>
    <small>${esc(b.tags.slice(0,2).join(" · "))}　${t("%1 roles",b.roles.length)}</small><span class="blurb">${esc(b.summary)}</span>`,"book","",`data-search="${esc(terms(b))}"`)).join("")
  return stagePage(top,scroller(heading+`<div class="libraryTop"><h2>${t("What shall we play?")}</h2><small class="cut">${esc(state.ownerName)}</small></div>
    <input class="findBook" type="search" data-field="search" value="${esc(ui.search)}" placeholder="${t("Search stories, characters or genres")}" aria-label="${t("Search stories, characters or genres")}">
    <div class="filters xscroll">${topics.map(tag=>B("filter:"+tag,esc(tag)||t("All"),ui.filter===tag?"chosen":"")).join("")}</div>
    <div class="books">${books}</div><p hidden class="footnote">${t("No stories found")}</p>`,"library"))
}
function chooseRole() {
  const b=current(), incoming=!!room
  const free = r=>!incoming || room.available.includes(r.id)
  const choices=b.roles.map(c=>{
    const selected=ui.seat===c.id
    const taken=room?.players.includes(c.id)
    const iconOrName=free(c)?icon(selected?"circle-check":"circle",21):`<small>${taken?t("Taken by %1",person(c.id)):t("Unavailable")}</small>`
    return B("seat:"+c.id,stageFace(c,46)+`<span class="grow"><b>${esc(c.name)}</b> <small>${esc(c.role)}</small>
      ${c.about?`<span class="subline">${esc(c.about)}</span>`:""}</span>`+iconOrName,"castChoice"+(selected?" selected":""),"",`aria-pressed="${selected}" ${free(c)?"":"disabled"}`)
  }).join("")
  const lead = `<div class="chooseArt" ${jacketStyle(b)}><h2>${esc(b.title)}</h2><p>${esc(b.summary)}</p></div>
    <div class="sectionLine"><b>${incoming?t("Who will you join as?"):t("Who will you play?")}</b><small>${t("%1 roles",b.roles.length)}</small></div>`
  const seat = role(ui.seat), disabled=!seat||!free(seat)||blocked()
  const controls=incoming?(room.available.length?actButton("join",t("Join as %1",seat?.name),false,disabled):hint(t("No open roles")))+actButton("exit",t("My stories"),true) :
    !state.pilot?hint(t("Open a story invitation in this chat.")) :
    actButton("postTicket",t("Send to “%1”",state.ownerName),false,disabled)+actButton("confirmSolo",t("Play solo"),true,disabled)
  return stagePage(stageTop(t("Choose your role"),incoming?"close":"back"),
    scroller(lead+choices+`<p class="footnote">${t("AI plays the remaining roles when the story begins.")}</p>`,"casting"),controls)
}
function rehearsal() {
  const b=current(), alone=room.solo, ready=room.players.length>1
  const seated=room.players.map(id=>`<div>${stageFace(role(id),58)}<strong>${esc(senderName(id))}</strong><small>${esc(person(id))}</small></div>`)
  if(!ready && !alone) seated.push(`<div><span class="emptyFace">${icon("user-plus")}</span><strong>${t("Waiting for friends")}</strong><small>${state.invited?t("Invited"):""}</small></div>`)
  const hero=`<div class="hero" ${jacketStyle(b)}><div class="heroWords"><small>${esc(b.subtitle)}</small><h2>${esc(b.title)}</h2><span>${esc(b.places[0])}　·　${esc(b.time)}</span></div></div>`
  const noteText=ready||alone?t("AI plays the remaining roles when the story begins."):t("Friends can choose a role from the invitation.")
  const content=hero+`<div class="seats">${seated.join('<span class="diamond">✦</span>')}</div><p class="footnote">${noteText}</p>`
  const action = blocked()?`<div class="note">${loadMark()} ${t("Preparing the story…")}</div>`:
    !room.host?`<div class="note">${icon("clock",17)}${t("Waiting for %1 to start",person(room.hostRole))}</div>`:
    ready||alone?actButton("begin",t("Start story")):
    (state.invited?actButton("close",t("Return to chat")):actButton("invite",t("Send to “%1”",state.ownerName)))+
    actButton("confirmSolo",t("Start now with AI"),true)
  return stagePage(stageTop(esc(state.ownerName),"close",icBtn("own","book-open",t("My role"))),scroller(content,"lobbyHero"),
    action+(ready||!room.host?actButton("own",t("My role"),true):""))
}
const galleryPages = () => room.entries.filter(line=>line.illustrationId && line.illustrationStatus==="ready")
const captionFor = e => [current().places[e.at],e.time].filter(Boolean).map(esc).join(" · ")
const paintCache = new Map(), loadingShots = new Set()
let focusArt=""
const imageObserver=new IntersectionObserver(entries=>{
  for (const {isIntersecting,target} of entries) {
    if (!isIntersecting || !target.isConnected) continue
    const id=target.dataset.shot
    if (paintCache.has(id)) target.src=paintCache.get(id)
    else if(!loadingShots.has(id)) {
      loadingShots.add(id)
      send("image",{illustrationId:id})
    }
  }
},{rootMargin:"300px"})
function showImage(instance,id,url) {
  if(room?.id!==instance) return
  loadingShots.delete(id)
  if(url) {
    paintCache.set(id,url)
    if(paintCache.size>14) paintCache.delete(paintCache.keys().next().value)
  }
  for(const img of stage.querySelectorAll("[data-shot]")) {
    if(img.dataset.shot!==id) continue
    if(url) img.src=url
    else {
      imageObserver.unobserve(img)
      const button=img.closest("button")
      if(button) {
        button.dataset.act="loadShot:"+id
        button.innerHTML=icon("image-off",18)+t("Retry")
        button.classList.add("pendingArt")
      } else {
        img.remove()
        toast(t("Could not load image"))
      }
    }
  }
}
function imageLine(e) {
  const id=e.illustrationId
  if(e.illustrationStatus==="failed") return B("redraw:"+id,icon("refresh-cw",17)+t("Retry illustration"),"picture pendingArt")
  if(e.illustrationStatus!=="ready") return `<div class="pendingArt">${loadMark()} ${t("Drawing this scene…")}</div>`
  return B("viewShot:"+id,`<span><img data-shot="${esc(id)}" class="illustration" alt="${captionFor(e)}"></span><span>${icon("maximize-2",14)} ${captionFor(e)}</span>`,"picture")
}
function stageViewer() {
  const list=galleryPages(), index=Math.max(0,list.findIndex(e=>e.illustrationId===focusArt)), e=list[index]
  if(!e) return ""
  const arrow=(dir,iconName)=>list.length>1?icBtn("viewShot:"+list[(index+list.length+dir)%list.length].illustrationId,iconName,dir===1?t("Next image"):t("Previous image")):""
  return `<div class="viewer" role="dialog" aria-modal="true">${closeBtn()}<img data-shot="${esc(e.illustrationId)}" alt="${captionFor(e)}">
    <div class="flex">${arrow(-1,"chevron-left")}<span>${captionFor(e)}　${index+1} / ${list.length}</span>${arrow(1,"chevron-right")}</div></div>`
}
function* scriptEntries(lines) {
  let shot
  for(const line of lines) {
    if(shot && (line.illustrationId || line.round!==shot.round || line.at!==shot.at || line.time!==shot.time)) {
      yield shot
      shot=undefined
    }
    if(line.illustrationId && line.round!=null) shot=line
    else yield line
  }
  if(shot) yield shot
}
function scriptLines() {
  let html=`<div class="cap">${esc(current().chapter)}</div>`
  let last
  for(const e of scriptEntries(room.entries)) {
    const changed=last && (last.at!==e.at || last.time!==e.time)
    if(changed)html+=`<div class="cap">${captionFor(e)}</div>`
    const same=!changed && e.speaker===last?.speaker && e.speaker!=="story" && !last.illustrationId
    last=e
    if(e.illustrationId) {html+=imageLine(e);continue}
    const text=(e.target?`<em>@${esc(senderName(e.target))} </em>`:"")+readable(e.text)
    const c=role(e.speaker)
    if(!c) html+=`<p class="narr">${passage(e,text)}</p>`
    else if(c.id===room.me && !e.opening) html+=`<div class="mine"><small>${esc(c.name)} · ${t("You")}</small><p>${text}</p></div>`
    else {
      const sub=!e.opening && room.players.includes(c.id)?esc(person(c.id))+" · "+t("Human"):esc(c.role)
      const label=`<div class="speaker"><b>${esc(c.name)}</b><small class="cut">${sub}</small></div>`
      html+=`<div class="speak${same?" continuation":""}">${same?"":stageFace(c,36)}<div class="grow">${same?"":label}
        <p class="${e.kind==="action"?"movement":""}">${passage(e,text)}</p></div></div>`
    }
  }
  return html
}
function stageComposer() {
  const me=esc(senderName(room.me))
  if(room.phase==="ended") return `<div class="controls"><div class="note">${icon("book-open",17)} ${t("Archive")}${link("exit",t("My stories"))}</div></div>`
  if(room.phase==="paused") return `<div class="controls"><div class="note">${t("Paused")} ${room.host?link("resume",t("Resume")):""}</div></div>`
  if(!playTurn() || blocked()) return `<div class="controls"><div class="note" role="status">${blocked()?loadMark():icon("clock-3",17)}
    ${state.offline?t("Reconnecting…"):blocked()?t("The story is continuing…"):t("Waiting for %1. The story pauses here.",senderName(room.waiting))}</div></div>`
  return `<div class="controls writeArea"><div class="turn">${icon("pencil",16)}${t("Your turn · %1",senderName(room.me))}</div>
    <div class="composer"><textarea data-field="message" class="message" rows="1" maxlength="1600" enterkeyhint="send" placeholder="${t("Speak, or put an action in parentheses…")}" aria-label="${t("Your action or dialogue")}">${esc(draft())}</textarea>
    <div class="flex">${B("at","@","at",t("Talk to someone"))}<small class="grow cut">${me+" · "+t("Visible to this cast")}</small>
    ${B("send",icon("arrow-up",20),"send",t("Send"),draft().trim()?"":"disabled")}</div></div></div>`
}
function prologuePage() {
  const book = current(), intro = room.prologue, me = role(room.me)
  const speaker = intro.cues?.length ? icBtn("introVoice","volume-2",t("Read prologue"),"round prologueVoice") : ""
  const setting = [intro.at, intro.time].filter(Boolean).map(esc).join("　·　")
  const hero = `<div class="prologueArt" ${jacketStyle(book)}><h2>${esc(book.title)}</h2><small>${setting}</small></div>`
  const paragraphs = intro.text.split(/\n{2,}/).map((text,index) => index === 1 ?
    `<div class="perspective" data-paragraph="1">${stageFace(me,44)}<div><strong>${esc(text)}</strong><small>${esc(me.role)}</small></div>${icon("lock",15)}</div>` :
    `<p data-paragraph="${index}">${readable(text)}</p>`).join("")
  return stagePage(stageTop(t("Prologue"),"close",speaker),
    scroller(hero+`<article class="prologueText">${paragraphs}</article>`,"prologueScroll"),
    actButton("enterStory",t("Enter the story")))
}

function readerPage() {
  const b=current(), list=galleryPages()
  const top=`<div class="sceneHero" ${jacketStyle(b)}><div class="grow"><h2>${esc(b.title)}</h2><small>${esc(b.subtitle)}</small></div>
    ${B("own",`<small>${t("Your role")}</small><strong>${esc(senderName(room.me))}</strong>`,"vert")}</div>
    <div class="placeBar flex">${chatButton()}<span class="cut grow">${icon("map-pin",15)}${esc(placeName())}</span>
    <span class="time cut">${esc(room.time||b.time)}</span>${headphones()}
    ${icBtn("company","users",t("Cast"),"round",19)}${icBtn("saved","book-open",t("My stories"),"round",18)}</div>`
  const people=b.roles.map(c=>B("who:"+c.id,stageFace(c,30)+`<small>${esc(c.name)}${room.players.includes(c.id)?`<em>${c.id===room.me?t("You"):t("Human")}</em>`:""}</small>`,c.id===room.me?"self":"",c.name+" · "+c.role)).join("")
  const cast=`<div class="castline"><div class="flex"><span class="grow cut">${t("Cast · %1",b.roles.length)}</span>
    ${list.length?B("viewShot:"+list.at(-1).illustrationId,icon("image",14)+t("Album %1",list.length)):""}</div><div class="people xscroll">${people}</div></div>`
  return shell(top+cast,scroller(scriptLines(),"script"),stageComposer(),"theatre reading")
}
function stageView() {
  if(!room) return ui.page==="roles"&&current()?chooseRole():bookcase(ui.page==="runs")
  if(!room.me) return chooseRole()
  if(room.phase==="lobby") return rehearsal()
  if(state.showingPrologue && room.prologue) return prologuePage()
  return readerPage()
}
function readingPanel() {
  const [mode,id]=ui.panel.split(":")
  if(mode==="viewer") return stageViewer()
  if(mode==="confirmSolo") return panel("Play solo",hint(t("AI will play the other roles. Friends cannot join after the opening.")),actButton(room?"begin":"startAlone",t("Start story")))
  if(mode==="saved") {
    const actions=room.host&&room.phase!=="ended"?group(
      row(room.phase==="paused"?"resume":"pause",room.phase==="paused"?"play":"pause",room.phase==="paused"?t("Resume"):t("Pause")),
      row("finish","square",t("End story"))):""
    return panel("My stories",mini(current(),t("Your role")+" · "+esc(senderName(room.me)))+hint(t("Progress is saved. Open this chat to continue."))+group(row("voice","headphones",t("Voice settings")))+actions,actButton("exit",t("My stories")))
  }
  if(mode==="bio" && role(id)) {
    const c=role(id)
    return sheet("",esc(c.name),`<div class="private">${stageFace(c,58)}${esc(c.role)}</div>`+hint(esc(c.about||c.role)),
      actButton("company",t("Cast"),true))
  }
  if(["own","at","company"].includes(mode)) {
    const mention=mode==="at", me=role(room.me), self=room.self
    const secret=[self?.brief||room.brief,self?.relationship,self?.goal].filter(Boolean).map(x=>`<p>${readable(x)}</p>`).join("")
    const top=mention ? hint(t("Everyone here can hear an @.")):`<div class="private">${stageFace(me,54)}
      <div><b>${esc(me.name)}</b><p>${esc(me.role)} · ${t("You")}</p></div></div>
      <div class="miniLabel">${icon("lock",14)} ${t("Only you know")}</div>${secret}<div class="miniLabel">${t("Cast")}</div>`
    const people=current().roles.filter(c=>c.id!==room.me && (!mention||inReach(c.id))).map(c=>{
      const label=room.players.includes(c.id)?esc(person(c.id)):room.phase==="lobby"?t("Available"):"AI"
      return B("who:"+c.id,stageFace(c,40)+`<span class="grow"><b>${esc(c.name)}</b><small>${esc(c.role)}</small></span>
        <small>${label}</small>${playTurn()&&inReach(c.id)?" @":""}`,"sheetRow")
    }).join("")
    const replay = mode==="own" && room.prologue && room.phase!=="lobby" ?
      actButton("readPrologue",t("Revisit prologue"),true) : ""
    return panel(mention?"Talk to someone":mode==="own"?"My role":"Cast",top+people,replay)
  }
  return activeSheet()
}
function stageAction(action,id) {
  if(action==="enterStory" || action==="readPrologue") {
    send(action)
  } else if(action==="introVoice") {
    if(speaking()) stopAudio()
    else readPrologue()
  } else if(action==="book") {
    ui.book=id
    ui.seat=roles()[0]?.id
    navigatePage("roles")
  } else if(action==="startAlone"||action==="postTicket") {
    dismissPanels()
    if(!state.busy&&ui.seat) send("create",{book:ui.book,target:ui.seat,allowLate:false,flag:action==="postTicket"})
  } else if(action==="invite") send("invite")
  else if(action==="who") {
    const c=role(id)
    if(!c) return true
    if(id===room.me) showPanel("own")
    else if(playTurn()&&!blocked()&&inReach(id)) {
      const next="@"+c.name+" "+draft().replace(/^[@＠]\S+\s*/u,"")
      ui.messages.set(messageKey(),next.slice(0,1600))
      dismissPanels()
      render()
      stage.querySelector(".message")?.focus({preventScroll:true})
    } else showPanel("bio:"+id)
  } else if(action==="viewShot") {
    focusArt=id
    showPanel("viewer")
  } else if(action==="loadShot") render()
  else if(action==="redraw") send("retryImage",{illustrationId:id})
  else if(action==="back" && ui.page==="runs" && !ui.panel) navigatePage("shelf",true)
  else return false
  return true
}
function adjustReader() {
  const input=stage.querySelector(".composer textarea")
  if(!input) return
  input.style.height="30px"
  input.style.height=Math.min(93,Math.max(30,input.scrollHeight+2))+"px"
  stage.querySelector(".composer .send").disabled=blocked()||!input.value.trim()
}
