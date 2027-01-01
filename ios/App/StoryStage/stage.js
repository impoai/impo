"use strict"

let lastPage = ""
let lastPanel = ""
let lastLane = ""
let compose = false
let delayed
let timer
let previousY = 0
let followEnd = false
const positions = new Map()

function toast(message) {
  const el = document.getElementById("toast")
  el.textContent = message
  el.hidden = false
  clearTimeout(timer)
  timer = setTimeout(() => { el.hidden = true },2400)
}
function banner() {
  const el = document.getElementById("banner")
  let text = ""
  let action = ""
  let close = ""
  if (state.issue || state.offline) {
    text = state.issue || t("Reconnecting…")
    if (state.retryable || state.offline || !state.books.length) action = link("retry",t("Retry"))
    if (!state.retryable && !state.offline) close = "dismissError"
  } else if (room && playback.status === "failed") {
    text = t("Audio unavailable. Your story is saved.")
    action = link("retryAudio",t("Retry"))
    close = "stop"
  }
  el.hidden = !text
  el.innerHTML = text ? icon("circle-alert",17) + '<span class="grow">' + esc(text) + '</span>' + action +
    (close ? icBtn(close,"x",t("Close"),"bare",17) : "") : ""
}

function onPage(page, reset = false) {
  if (reset) ui.stack = []
  else if (ui.page !== page) ui.stack.push(ui.page)
  ui.page = page
  ui.panel = ""
  ui.overlay = []
}
function navigatePage(page, reset) { onPage(page,reset); render() }
function showPanel(act) {
  if (ui.panel && ui.panel !== act) ui.overlay.push(ui.panel)
  ui.panel = act
  render()
}
function dismissPanels() { ui.panel = ""; ui.overlay = [] }
function backAction() {
  if (ui.panel) {
    if (ui.panel === "voice" && playback.track?.target) stopAudio()
    ui.panel = ui.overlay.pop() || ""
    render()
    return
  }
  if (ui.stack.length) {
    ui.page = ui.stack.pop()
    render()
  } else if (room) returnToRoom()
  else navigatePage("shelf",true)
}
function returnToRoom() {
  if (!room) { navigatePage("shelf",true); return }
  ui.lane = "act"
  ui.target = ""
  navigatePage(!room.me ? "incoming" : room.phase === "lobby" ? "lobby" : "play",true)
}
function showLane(lane,target = "",focus = false) {
  if (!room?.me) return
  if (lane !== "act" && lane !== "address") stopAudio()
  ui.target = target
  ui.lane = lane
  followEnd = true
  navigatePage("play",true)
  if (focus) stage.querySelector(".message")?.focus({preventScroll:true})
}

function contents() {
  if (stageBook()) return stageView()
  if (state.loading && !state.books.length) return shell(topBar(t("Play a story"),"close"),'<div class="flex center grow">' + loadMark() + '</div>')
  switch (ui.page) {
    case "incoming": return detail(true)
    case "detail": return detail()
    case "roles": return seatView()
    case "identity": return identity()
    case "lobby": case "solo": return lobby()
    case "play": return player()
    case "roster": return roster()
    case "journal": return journal()
    case "album": return artView()
    case "recap": return recap()
    default: return player()
  }
}

function render() {
  document.documentElement.classList.toggle("dark",!!state.dark)
  document.documentElement.lang = state.language || "en"
  if (ui.page === "play") for (const e of laneEntries()) ui.mark.set(e.id,true)
  const key = [ui.page,room?.id,ui.page === "play" ? messageKey() : "",ui.page === "journal" ? ui.tab : ""].join("/")
  const oldBody = stage.querySelector(".page > .yscroll")
  const oldSheet = stage.querySelector(".sheetBody")
  const same = lastPage === key
  const keepSheet = same && lastPanel === ui.panel
  const near = oldBody && oldBody.scrollHeight - oldBody.clientHeight - oldBody.scrollTop < 88
  const left = same ? stage.querySelector(".xscroll")?.scrollLeft || 0 : 0
  if (oldBody) positions.set(lastPage,Math.max(0,oldBody.scrollTop))
  if (!same && ui.page === "prologue") positions.delete(key)
  const sheetY = keepSheet ? oldSheet?.scrollTop ?? 0 : 0
  const focus = document.activeElement
  const name = focus?.dataset?.field
  const selection = name ? [focus.selectionStart,focus.selectionEnd] : []
  const page = contents()
  const overlays = stageBook() ? readingPanel() : activeSheet()
  const holder = document.createElement("template")
  holder.innerHTML = page + overlays
  const oldPage = stage.firstElementChild
  const newPage = holder.content.firstElementChild
  const writer = oldPage?.querySelector(".writeArea")
  const newWriter = newPage?.querySelector(".writeArea")
  const preserve = same && ui.page === "play" && !ui.panel && !lastPanel && writer && newWriter &&
    writer.querySelector(".message") && newWriter.querySelector(".message") && lastLane === messageKey()
  if (preserve) {
    for (const child of Array.from(oldPage.children)) if (child !== writer) child.remove()
    for (const child of Array.from(newPage.children)) if (child !== newWriter) oldPage.insertBefore(child,writer)
    writer.firstElementChild.replaceWith(newWriter.firstElementChild)
    const input = writer.querySelector(".message")
    if (input.value !== draft()) input.value = draft()
    writer.querySelector(".send").disabled = blocked()
  } else {
    stage.replaceChildren(holder.content)
    if (name && same && keepSheet) {
      const next = stage.querySelector('[data-field="' + name + '"]')
      if (next) {
        next.focus({preventScroll:true})
        if (selection[0] !== null) next.setSelectionRange(...selection)
      }
    }
  }
  if (room?.stagePlay) adjustReader()
  filterBooks()
  coverObserver.disconnect()
  visibleCovers.clear()
  for (const cover of stage.querySelectorAll("[data-cover]")) coverObserver.observe(cover)
  imageObserver.disconnect()
  for (const img of stage.querySelectorAll("[data-shot]")) imageObserver.observe(img)
  const body = stage.querySelector(".page > .yscroll")
  if (body) {
    const fresh = !positions.has(key)
    const chat = ui.page === "play"
    const longHistory = chat && laneEntries().length > 6 && !room.entries.every(e => e.opening)
    const scrollEnd = chat && !(playback.continuous && speaking()) && (followEnd || (same && near && !ui.panel) || (fresh && (longHistory || !inPublic())))
    body.scrollTop = scrollEnd ? body.scrollHeight : (positions.get(key) || 0)
    if (chat) followEnd = false
  }
  if (same && left) {
    const strip = stage.querySelector(".xscroll")
    if (strip) strip.scrollLeft = left
  }
  if (overlays) {
    stage.firstElementChild.inert = true
    const scroll = stage.querySelector(".sheetBody")
    if (scroll) scroll.scrollTop = sheetY
  }
  if (state.busy || state.loading) for (const el of stage.querySelectorAll(".major,.minor,[data-act=begin],[data-act=create],[data-act=postTicket],[data-act=startAlone]")) el.disabled = true
  if (!same) followLine = ""
  lastPage = key
  lastLane = room ? messageKey() : ""
  lastPanel = ui.panel
  banner()
  paintSound()
}

function frame(next) {
  if (compose && next.room?.id === room?.id && room?.phase === next.room?.phase) { delayed = next; return }
  delayed = null
  const before = room
  const previous = state
  room = next.room || null
  state = next
  prefs = {...prefs,...next.settings}
  if (!prefs.narrate && !prefs.talk) prefs.narrate = prefs.talk = true
  if (room?.id !== before?.id) {
    playback = {status:"idle"}
    hideListeningTip()
    ui.lane = "act"
    ui.target = ""
    ui.tab = "notes"
    ui.seat = room?.available?.[0] || ""
    paintCache.clear()
    loadingShots.clear()
    ui.album = ""
    ui.expanded = false
    ui.selected.clear()
    ui.mark.clear()
    ui.messages.clear()
    ui.outbox = null
    ui.lastAck = ""
    positions.clear()
    if (!room) onPage(ui.replay ? "shelf" : "runs",true)
    else {
      ui.replay = ""
      for (const entry of room.entries) ui.mark.set(entry.id,true)
      onPage(!room.me ? "incoming" : room.phase === "lobby" ? "lobby" : room.phase === "ended" && !room.stagePlay ? "recap" : "play",true)
    }
  } else if (room) {
    if (room.stagePlay) {
      if (!room.me && !room.available.includes(ui.seat)) ui.seat = room.available[0] || ""
      if (room.me && (before.me !== room.me || room.phase !== before.phase)) {
        onPage(room.phase === "lobby" ? "lobby" : "play",true)
      }
    } else if (!before.me && room.me) onPage("identity",true)
    else if (room.phase !== before.phase) {
      if (room.phase === "ended") {
        ui.lane = "act"
        ui.target = ""
        onPage("recap",true)
      } else if (room.me && room.phase === "playing" && ["lobby","solo"].includes(ui.page)) {
        onPage("play",true)
      } else if (!room.me && ui.page === "roles" && !room.available.includes(ui.seat)) ui.seat = room.available[0] || ""
    }
    if (!room.me && ui.page === "roles" && !room.available.includes(ui.seat)) ui.seat = room.available[0] || ""
    if (before.host && !room.host) dismissPanels()
    if (room.scene !== before.scene) {
      dismissPanels()
      if (ui.lane === "address") { ui.lane = "act"; ui.target = "" }
      if (!playback.continuous && !next.showingPrologue) stopAudio()
      followEnd = true
    }
  }
  if (next.sent && next.sent !== ui.lastAck) {
    ui.lastAck = next.sent
    const job = ui.outbox
    if (job?.nonce === next.sent) {
      if (ui.messages.get(job.key) === job.text) ui.messages.delete(job.key)
      if (job.action === "reveal" && room) { ui.lane = "act"; ui.target = ""; onPage("play",true) }
      ui.outbox = null
    }
  }
  if (next.invited && !previous.invited && !room?.stagePlay && room?.id === before?.id) toast(t("Invited"))
  const intro = next.showingPrologue && room?.prologue
  if (intro && ui.page !== "prologue") onPage("prologue",true)
  if (!intro && ui.page === "prologue") {
    followEnd = false
    onPage("play",true)
  }
  if (!intro && !previous.showingPrologue) autoplay(before)
  render()
  if (intro && prefs.narrate && (!previous.showingPrologue || before?.id !== room.id)) readPrologue()
}
function submit(action,data = {},key = "") {
  if (!room || blocked()) return
  const nonce = String(Date.now()) + "-" + String(Math.random()).slice(2)
  ui.outbox = {nonce,action,key,text:ui.messages.get(key)}
  followEnd = true
  if (action !== "reveal") dismissPanels()
  send(action,{...data,nonce})
}

function postMessageText() {
  const text = draft().trim()
  if (!text || blocked() || !room || (room.stagePlay && !playTurn())) return
  const key = messageKey()
  if (ui.lane === "act" && /^[@＠]/u.test(text)) {
    const match = text.slice(1).trimStart()
    const candidates = [...current().roles.map(c => ({target:c.id,names:[c.name,c.id]})),{target:"director",names:["导演","導演","director",t("Director")]}]
      .flatMap(c => c.names.map(name => ({target:c.target,name}))).sort((a,b) => b.name.length - a.name.length)
    const found = candidates.find(c => match.toLocaleLowerCase().startsWith(c.name.toLocaleLowerCase()))
    if (!found || (room.stagePlay && found.target==="director")) { showPanel("at"); return }
    const hint = found.target === "director"
    if (!hint && (!inReach(found.target) || found.target === room.me)) { toast(t("They left the scene. Your message was not sent.")); return }
    const spoken = match.slice(found.name.length).replace(/^[\s,，:：]+/,"")
    if (room.stagePlay && !spoken) { stage.querySelector(".message")?.focus(); return }
    if (!spoken) {
      ui.messages.delete(key)
      showLane(hint ? "hint" : "address",hint ? "" : found.target,true)
      return
    }
    if (hint) {
      ui.messages.delete(key)
      showLane("hint")
      ui.messages.set(messageKey(),spoken)
      submit("hint",{text:spoken},messageKey())
    } else submit("address",{target:found.target,text:spoken},key)
    return
  }
  const data = {text}
  if (ui.lane === "private" || ui.lane === "address") data.target = ui.target
  submit(ui.lane,data,key)
}

function insertText(text) {
  if (!text) return
  const next = (draft() + text).slice(0,1600)
  ui.messages.set(messageKey(),next)
  dismissPanels()
  render()
  stage.querySelector(".message")?.focus({preventScroll:true})
}

function leave(replay = false) {
  if (state.busy) return
  ui.replay = replay ? room.ownerId : ""
  if (replay) { ui.search = ""; ui.filter = "" }
  send("library")
}

function act(command) {
  const [action,id] = command.split(":")
  if (action === "noop") return
  if (action === "back" && ui.panel) { backAction(); return }
  if (state.loading && !["close","dismissError","stop"].includes(action)) return
  if (state.busy && ["exit","back","open","create","retry","join","invite","roles","book","replay"].includes(action)) return
  if (stageBook() && stageAction(action,id)) return
  switch(action) {
    case "close": case "retry": case "dismissError": send(action); return
    case "back": backAction(); return
    case "exit": leave(); return
    case "reload": send("library"); return
    case "replay": leave(true); return
    case "return": returnToRoom(); return
    case "cancelReplay": ui.replay = ""; break
    case "shelf": navigatePage("shelf",true); return
    case "runs": case "solo": case "roster": case "journal": case "identity": case "album": case "recap":
      navigatePage(action); return
    case "open": send("open",{id}); return
    case "filter":
      ui.filter = command.slice(7)
      stage.querySelector(".page > .yscroll")?.scrollTo(0,0)
      break
    case "clear": ui.search = ""; ui.filter = ""; break
    case "expand": ui.expanded = true; break
    case "roles":
      ui.seat = room ? (room.available.includes(ui.seat) ? ui.seat : room.available[0]) : ui.seat || roles()[0]?.id
      navigatePage("roles")
      return
    case "seat": ui.seat = id; break
    case "join": submit("join",{target:ui.seat}); return
    case "invite": if (room.host) showPanel("invite"); return
    case "confirmInvite": dismissPanels(); send("invite"); break
    case "transfer": submit("handoff",{target:id}); return
    case "begin": case "pause": case "resume": case "end": case "continue": submit(action); return
    case "switch":
      if (id === "late") ui.late = !ui.late
      else if (id === "admission") { submit("admission",{allowLate:!room.allowLate}); return }
      else settingsChange(id,!prefs[id])
      break
    case "tab": ui.tab = id; break
    case "print": ui.album = id; break
    case "write": showLane("act","",true); return
    case "lounge": case "hint": showLane(action); return
    case "target":
      if (!inReach(id)) { toast(t("They left the scene. Your message was not sent.")); return }
      showLane("address",id,true)
      return
    case "thread": showLane("private",id,true); return
    case "idea": {
      const idea = room.choices[Number(id)]
      if (idea) {
        showLane("act")
        if (draft()) insertText(idea)
        else submit("act",{text:idea})
      }
      return
    }
    case "question": {
      const txt = [t("What did I miss?"),t("Who is here?"),t("What could I do next?")][Number(id)]
      if (txt) submit("hint",{text:txt})
      return
    }
    case "send": postMessageText(); return
    case "go": submit("move",{place:Number(id)}); return
    case "reveal": {
      const key = "share:" + room.id + ":" + room.scene
      const text = ui.messages.get(key)?.trim()
      if (text) submit("reveal",{text},key)
      else stage.querySelector('[data-field="reveal"]')?.focus()
      return
    }
    case "symbol": insertText(symbols[Number(id)]); return
    case "audition": audition(id); return
    case "reader": settingsChange("reader",id); audioCommand("play",[{target:id}]); break
    case "rate": settingsChange("speed",Number(id)); backAction(); return
    case "readFrom": readFrom(); return
    case "headphones": toggleReading(); return
    case "line": linePlayback(command.slice(5)); return
    case "stop": stopAudio(); return
    case "retryAudio": retryAudio(); return
    default: showPanel(command); return
  }
  render()
}

document.addEventListener("click",event => {
  const node = event.target.closest("[data-act]")
  if (!node || node.disabled || node.closest("[inert]")) return
  act(node.dataset.act)
})
stage.addEventListener("input",event => {
  const {field} = event.target.dataset
  const value = event.target.value
  if (field === "search") { ui.search = value; filterBooks() }
  if (field === "message") { ui.messages.set(messageKey(),value); if (room?.stagePlay) adjustReader() }
  if (field === "reveal") ui.messages.set("share:" + room.id + ":" + room.scene,value)
})
stage.addEventListener("compositionstart",() => { compose = true })
stage.addEventListener("compositionend",() => {
  compose = false
  if (delayed) frame(delayed)
})
stage.addEventListener("keydown",event => {
  if (compose || event.isComposing) return
  if (playback.continuous && event.target.hasAttribute("data-entry") && ["Enter"," "].includes(event.key)) {
    event.preventDefault()
    linePlayback(event.target.dataset.entry)
    return
  }
  if (event.key === "Escape") { event.preventDefault(); backAction() }
  if (event.key === "Enter" && event.target.dataset.field === "message") {
    event.preventDefault()
    postMessageText()
  }
})
function resize() {
  const screen = window.visualViewport
  const height = screen?.height ?? window.innerHeight
  const compact = document.activeElement?.matches("input,textarea") && (height < 560 || height < window.innerHeight - 100)
  document.documentElement.classList.toggle("typingNow",!!compact)
  document.documentElement.style.setProperty("--vh",Math.round(Math.min(height,window.innerHeight)) + "px")
  if (height < previousY && compact && ui.page === "play" && !ui.panel && !playback.continuous) {
    const body = stage.querySelector(".timeline, .script")
    if (body) body.scrollTop = body.scrollHeight
  }
  previousY = height
}
window.visualViewport?.addEventListener("resize",resize)
window.addEventListener("resize",resize)
stage.addEventListener("focusin",resize)
stage.addEventListener("focusout",() => requestAnimationFrame(resize))
resize()
window.ImpoStage = {frame,sound,image:showImage,cover:showCover}
