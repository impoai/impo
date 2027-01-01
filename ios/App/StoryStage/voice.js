"use strict"

let prefs = {talk:true, narrate:true, reader:"night", speed:1}
let playback = {status:"idle"}
let followLine = ""
let tipEntry = ""
let tipTimer
const speeds = [0.85,1,1.15,1.35]
const speaking = () => ["loading","playing","paused"].includes(playback.status)
const audioCommand = (target, clips) => send("sound",{ target, narrator:prefs.reader, rate:prefs.speed, clips })
function stopAudio() {
  hideListeningTip()
  if (playback.continuous || speaking() || playback.status === "failed") audioCommand("stop")
}
const voiceBy = id => room.voices?.find(v => v.id === id)
const allowedLine = z => z.speaker === "story" ? prefs.narrate : prefs.talk
const asTrack = ({entryId,part}) => ({entryId,part})
const cues = entries => entries.flatMap(e => (e.cues || []).map((cue,part) => ({...cue,entryId:e.id,part})))
const readableEntry = e => e.cues?.some(allowedLine)
function headphones() {
  const tip = `<span class="listeningTip" role="status"${tipEntry ? "" : " hidden"}>${t("Tap here to keep listening")}</span>`
  return B("headphones",icon("headphones",19) + tip,"round headphones",t("Continuous reading"),`aria-pressed="${!!playback.continuous}"`)
}
function hideListeningTip() {
  if (!tipEntry) return
  clearTimeout(tipTimer)
  tipEntry = ""
  const tip = stage.querySelector(".listeningTip")
  if (tip) tip.hidden = true
}
function showListeningTip(id) {
  if (tipEntry) { tipEntry = id; return }
  if (!state.showListeningTip) return
  const tip = stage.querySelector(".listeningTip")
  if (!tip || !tip.parentElement.getClientRects().length) return
  tipEntry = id
  tip.hidden = false
  tipTimer = setTimeout(hideListeningTip,4000)
  send("listeningTipSeen")
}
document.addEventListener("visibilitychange",() => { if (document.hidden) hideListeningTip() })
function passage(e, text) {
  if (!e.cues?.length || !isPublicEntry(e)) return text
  const seek = playback.continuous ? ' role="button" tabindex="0"' : ""
  const label = t(playback.continuous ? "Read from here" : "Read this line")
  return `<span data-entry="${esc(e.id)}"${seek}>${text}</span>` +
    B("line:" + e.id,icon("volume-2",15),"speakerButton",label)
}
stage.addEventListener("click",event => {
  if (!playback.continuous || ui.panel || window.getSelection()?.isCollapsed === false) return
  const node = event.target.closest("[data-entry]")
  if (node) linePlayback(node.dataset.entry)
})
function autoplay(previous) {
  if (!playback.continuous || room?.id !== previous?.id || !room?.me || !inPublic() || document.hidden) return
  const before = new Set(previous.entries.map(e => e.id))
  const fresh = publicEntries().filter(e => !before.has(e.id))
  const tracks = cues(fresh).filter(allowedLine).map(asTrack)
  if (tracks.length) audioCommand("append",tracks)
}

function settingsChange(key,value) {
  prefs[key] = value
  send("settings",{settings:prefs})
  if (key === "speed") audioCommand("rate")
  if (key === "reader") stopAudio()
}
function audition(id) {
  if (playback.track?.target === id && speaking()) { stopAudio(); return }
  if (voiceBy(id)) audioCommand("play",[{target:id}])
}
function linePlayback(id) {
  const entry = publicEntries().find(e => e.id === id)
  if (!entry?.cues?.length) return
  const lines = cues([entry])
  if (playback.continuous) { readFrom(lines[0]); return }
  if (playback.track?.entryId === id && speaking()) { stopAudio(); return }
  audioCommand("play",lines.map(asTrack))
}
function readFrom(start, resume = false) {
  const after = resume && tipEntry ? tipEntry : undefined
  hideListeningTip()
  if (ui.page !== "play" || !inPublic()) returnToRoom()
  else if (ui.panel) { dismissPanels(); render() }
  followLine = ""
  send("sound",{target:"play",flag:true,resume,after,clips:start ? [asTrack(start)] : [],settings:prefs,narrator:prefs.reader,rate:prefs.speed})
}
function toggleReading() {
  if (playback.continuous) stopAudio()
  else readFrom(null,true)
}
const readerLabel = id => t(id === "night" ? "Male · Calm" : "Female · Gentle")
const indicator = id => '<span class="voiceMark" data-audition="' + esc(id) + '">' + icon("circle-play",21) + '</span>'
function voiceRow(v) {
  const c = role(v.id)
  return row("audition:" + v.id,room.stagePlay ? stageFace(c,33) : face(c,33),esc(c.name),esc(v.label),indicator(v.id))
}
function narratorPanel() {
  return panel("Narrator",group(...["night","clear"].map(id => row("reader:" + id,"book-open",readerLabel(id),
    esc(voiceBy(id)?.label || ""),tick(prefs.reader === id)))) + note("headphones",t("Select a narrator to hear a sample.")),primary("back",t("Done")))
}
function speedPanel() {
  return panel("Speed",group(...speeds.map(speed => row("rate:" + speed,"gauge",speed + "×","",tick(speed === prefs.speed)))))
}

function voices() {
  const cast = actors().map(c => voiceBy(c.id)).filter(Boolean)
  const available = publicEntries().some(readableEntry)
  const body = (available ? group(row("readFrom","circle-play",t("Read from the beginning"))) : "") +
    group(toggle("narrate",prefs.narrate,t("Narrator"),t("Scenes and movement"),!prefs.talk),
          toggle("talk",prefs.talk,t("Dialogue"),t("A voice for each character"),!prefs.narrate)) +
    group(row("narrator","book-open",t("Narrator"),readerLabel(prefs.reader)),
          row("speed","gauge",t("Speed"),"",tag(prefs.speed + "×"))) +
    listTitle(t("Voices"),tag(t("Chinese"))) +
    group(row("audition:" + prefs.reader,"headphones",t("Narrator"),esc(voiceBy(prefs.reader)?.label),indicator(prefs.reader)),
      ...cast.map(voiceRow)) +
    note("lock",t("Player input, hints, private and offstage conversations stay silent.")) +
    '<div id="voiceActivity"></div>'
  return panel("Story voices",body)
}

function readPrologue() {
  const intro = room?.prologue
  if (!state.showingPrologue || !intro?.cues?.length || document.hidden) return
  audioCommand("play",[{entryId:intro.id,part:0}])
}

function sound(next) {
  const refresh = next.status !== playback.status || next.continuous !== playback.continuous ||
    (state.showingPrologue && next.track?.part !== playback.track?.part) ||
    next.track?.target !== playback.track?.target || next.track?.entryId !== playback.track?.entryId
  playback = next
  if (!refresh || !room) return
  if (next.status === "failed" || next.continuous || next.track?.target) hideListeningTip()
  else if (next.status === "playing" && next.track?.entryId) showListeningTip(next.track.entryId)
  paintSound()
  if (state.showingPrologue && next.status === "playing") {
    stage.querySelector(".prologueText .spoken")?.scrollIntoView({
      block:"nearest",behavior:matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth"
    })
  }
  banner()
}

function paintSwitch() {
  const button = stage.querySelector(".headphones")
  const on = !!playback.continuous
  if (!on) followLine = ""
  if (!button || button.getAttribute("aria-pressed") === String(on)) return
  button.setAttribute("aria-pressed",String(on))
  for (const node of stage.querySelectorAll("[data-entry]")) {
    if (on) {
      node.tabIndex = 0
      node.setAttribute("role","button")
    } else {
      node.removeAttribute("tabindex")
      node.removeAttribute("role")
    }
    const speaker = node.nextElementSibling
    speaker.title = t(on ? "Read from here" : "Read this line")
    speaker.setAttribute("aria-label",speaker.title)
  }
}

function followPassage(node) {
  if (!node || ui.panel || !playback.continuous || followLine === node.dataset.entry) return
  const parent = node.closest(".yscroll")
  if (!parent) return
  followLine = node.dataset.entry
  const bounds = node.getBoundingClientRect()
  const viewport = parent.getBoundingClientRect()
  if (bounds.top < viewport.top || bounds.bottom > viewport.bottom) {
    const margin = Math.max(10,(viewport.height - bounds.height) / 2)
    parent.scrollBy({top:bounds.top - viewport.top - margin,behavior:matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth"})
  }
}

function paintSound() {
  paintSwitch()
  const current = playback.track
  const live = speaking()
  const intro = stage.querySelector(".prologueVoice")
  if (intro) {
    const reading = live && current?.entryId === room.prologue.id
    intro.innerHTML = reading ? (playback.status === "loading" ? loadMark() : solid("square",14)) : icon("volume-2",20)
    intro.title = t(reading ? "Stop reading" : "Read prologue")
    intro.setAttribute("aria-label",intro.title)
    for (const paragraph of stage.querySelectorAll("[data-paragraph]")) {
      const active = reading && Number(paragraph.dataset.paragraph) === current.part
      paragraph.classList.toggle("spoken",active)
    }
    return
  }
  const active = live && current?.entryId && stage.querySelector('[data-entry="' + CSS.escape(current.entryId) + '"]')
  const previous = stage.querySelector("[data-entry].now")
  for (const node of new Set([previous,active])) {
    if (!node) continue
    node.classList.toggle("now",node === active)
    const button = node.nextElementSibling
    const single = node === active && !playback.continuous
    button.innerHTML = single ? (playback.status === "loading" ? loadMark() : solid("square",12)) : icon("volume-2",15)
    button.title = t(single ? "Stop reading" : playback.continuous ? "Read from here" : "Read this line")
    button.setAttribute("aria-label",button.title)
  }
  followPassage(active)
  for (const mark of stage.querySelectorAll("[data-audition]")) {
    mark.innerHTML = live && current?.target === mark.dataset.audition ? (playback.status === "loading" ? loadMark() : solid("square",14)) : icon("circle-play",21)
  }
  const output = stage.querySelector("#voiceActivity")
  if (output) output.innerHTML = live && current?.target ? '<div class="flex center">' +
    (playback.status === "loading" ? loadMark() : icon("volume-2",17)) + link("stop",t("Stop reading")) + '</div>' : ""
}

function retryAudio() {
  if (state.showingPrologue) { readPrologue(); return }
  const item = playback.track
  if (!item) return
  if (item.target) audition(item.target)
  else if (playback.continuous) readFrom(null,true)
  else linePlayback(item.entryId)
}
