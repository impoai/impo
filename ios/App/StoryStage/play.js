"use strict"

const inPublic = () => ui.lane === "act" || ui.lane === "address"
const atScene = id => !!room?.here.includes(id)
const inReach = id => atScene(id) || !!room?.reach?.includes(id)
const canInteract = () => room?.me && room.phase === "playing"
const senderName = id => id === "story" ? t("Narrator") : id === "director" ? t("Director") : role(id)?.name ?? t("Player")
const messageKey = () => [room.id,ui.lane,ui.target,ui.lane === "lounge" ? "" : room.scene].join(":")
const draft = () => ui.messages.get(messageKey()) ?? ""
const privateParty = entry => entry.speaker === room.me ? entry.target : entry.speaker
const isScene = e => ["scene","arrival","personal"].includes(e.channel)
function laneEntries() {
  return room.entries.filter(e => inPublic() ? isScene(e) : e.channel === ui.lane &&
    (e.channel !== "private" || privateParty(e) === ui.target))
}
function audience() {
  if (ui.lane === "private") return t("Only you and %1",senderName(ui.target))
  if (ui.lane === "hint") return t("Director · Only you")
  if (ui.lane === "lounge") return t("Players only")
  const people = liveNames()
  return people.length ? t("Here · %1",people.length <= 3 ? people.join("、") : numbered(room.here.length)) : t("Only you")
}

function playerHeader() {
  const secret = ui.lane === "private"
  const pic = secret ? face(role(ui.target),68) : ui.lane === "hint" ? impoMark(68) : art(current().id,"circleIcon")
  const sub = inPublic() ? esc(placeName()) + " · " + esc(current().time) : audience()
  const title = B(secret ? "profile:" + ui.target : "roster",
    `<span class="liveIcon">${pic}<i class="${state.offline ? 'off' : ''}"></i></span><span class="glassTitle"><span>${laneTitle()}</span>${icon("chevron-right",13)}</span>`,"groupAgent")
  const location = `<span>${icon(secret ? "lock" : inPublic() ? "map-pin" : "message-circle",14)}${sub}</span><span>${inPublic() ? audience() : t("Back to group")}${arrow()}</span>`
  return `<div class="groupHead">${inPublic() ? chatButton() : icBtn("return","chevron-left",t("Back"),"round",23)}${title}${inPublic() ? headphones() : icBtn("voice","settings-2",t("Voice settings"))}</div>` +
    B(inPublic() ? "journal" : "return",location,"locationBar")
}

const eventLine = txt => '<div class="eventline"><span>' + txt + '</span></div>'
function storyLine(e, first) {
  if (e.channel === "arrival") return eventLine(passage(e,esc(e.text)))
  const pic = first && e.at === 0 && e.channel === "scene" ?
    B("album", art(imageKey()) + '<i>' + icon("maximize-2",14) + '</i>',"scenePic firstScene",t("View scene art")) : ""
  const privacy = e.channel === "personal" ? tag(icon("lock",12) + t("Only you")) : ""
  return '<div class="sceneBubble">' + pic + privacy + `<p class="prose">${passage(e,readable(e.text))}</p></div>`
}

function dialogue(e) {
  if (e.speaker === "director") return '<div class="directorCard"><b>' + icon("lock",14) + t("Director · Only you") + '</b><p>' + readable(e.text) + '</p></div>'
  const c = role(e.speaker)
  if (!c) return ""
  const isMe = room.me === c.id
  const npc = !room.players.includes(c.id)
  const secret = e.channel === "private" || e.channel === "hint"
  const call = e.channel === "scene" && e.target && !npc ? "<b>@" + esc(senderName(e.target)) + " </b>" : ""
  const bubble = `<div class="bubble">${passage(e,call + readable(e.text))}</div>`
  if (isMe) {
    const scope = secret ? icon("lock",11) + " " + audience() : e.channel === "personal" ? t("My action · Only you") : ""
    return '<div class="ownMsg"><div>' + (scope ? '<small>' + scope + '</small>' : "") + bubble + '</div>' + human(t("You"),Math.max(0,roles().indexOf(c)),32) + '</div>'
  }
  const profile = "profile:" + c.id
  const title = esc(npc ? c.name : person(c.id) + " · " + c.name)
  return `<div class="${npc ? "charMsg" : "otherMsg"}">${B(profile,face(c,npc ? 30 : 32),"faceBtn",c.name)}
    <div class="grow"><div class="speakerLine">${B(profile,title,"speakerName")}${npc ? tag("AI","miniAI") : ""}</div>${bubble}</div></div>`
}

function timeline() {
  const entries = laneEntries()
  let lastPlace = null
  const parts = entries.map((e,index) => {
    const move = inPublic() && lastPlace !== null && lastPlace !== e.at ? eventLine(icon("map-pin",13) + esc(current().places[e.at])) : ""
    lastPlace = e.at
    return move + (e.speaker === "story" ? storyLine(e,index === 0) : dialogue(e))
  })
  if (!parts.length) {
    if (ui.lane === "private") parts.push(note("lock",t("Only you and this character will see these messages.")))
    else if (ui.lane === "hint") parts.push('<div class="directorCard"><b>' + icon("book-open",16) + t("Ask the director") + '</b><p>' + t("A private hint does not advance the scene.") + '</p></div>' + directorIdeas())
    else if (ui.lane === "lounge") parts.push(note("users",t("Players can chat here. Characters cannot hear this.")))
  }
  if (blocked() && !state.offline && !state.retryable && !state.issue) parts.push(eventLine(loadMark() + t("Writing the next scene…")))
  if (room.phase === "ended") parts.push(eventLine(t("This play is archived.")))
  return scroller(parts.join(""),"timeline " + (entries.length < 7 ? "opening" : "ongoing"))
}

function directorIdeas() {
  return group(...[t("What did I miss?"),t("Who is here?"),t("What could I do next?")].map((txt,i) => row("question:" + i,"message-circle",txt,"",icon("arrow-up-right",16))))
}

function writerScope() {
  if (!inPublic()) return `<div class="vrow scope"><span class="flex">${icon(ui.lane === "lounge" ? "users" : "lock",14)}${audience()}</span>${link("return",t("Return to story"))}</div>`
  if (ui.lane === "address") {
    const c = role(ui.target)
    return `<div class="vrow scope">${link("at",face(c,26) + "@" + esc(c.name) + icon("chevron-down",12))}<span>${t("Everyone here can hear")}</span>${link("whisper:" + c.id,t("Speak privately"),"lock")}${icBtn("return","x",t("Cancel"),"bare",16)}</div>`
  }
  return '<div class="xscroll actionsBar">' + B("ideas",icon("lightbulb",15) + t("Act"),"actPill") +
    B("at","<b>@</b> " + t("Mention"),"actPill") + B("hint",icon("book-open",15) + t("Ask the director"),"actPill") +
    B("continue",icon("fast-forward",15) + t("Continue"),"actPill nextLine","",blocked() ? "disabled" : "") + '</div>'
}

function writer() {
  if (room.phase === "ended") return sticky(!inPublic() ? primary("return",t("Return to story")) :
    minor("journal",t("My notebook")) + primary("recap",t("Story recap")))
  if (ui.lane !== "lounge" && room.phase !== "playing") {
    if (room.phase === "lobby") return sticky(primary("return",t("Lobby")))
    return sticky(minor("lounge",t("Offstage chat")) + (room.host ? goButton("resume",t("Resume for everyone"),blocked()) : minor("exit",t("Back"))))
  }
  if ((ui.lane === "private" || ui.lane === "address") && !inReach(ui.target)) {
    return '<div class="writeArea">' + note("map-pin",t("%1 has left the scene.",senderName(ui.target))) + sticky(primary("return",t("Return to story"))) + '</div>'
  }
  const who = role(ui.target)?.name
  const placeholder = ui.lane === "private" ? t("Speak privately to %1…",who) : ui.lane === "hint" ? t("Ask without advancing the story…") :
    ui.lane === "lounge" ? t("Talk to players only…") : ui.lane === "address" ? t("Ask %1 in public…",who) : t("Act or @ a character…")
  const keyboard = `<div class="typing">${B("mode",impoMark(29),"summon",t("Choose how to speak"))}${field("message",draft(),placeholder,"message",'maxlength="1600" autocomplete="off" enterkeyhint="send"')}${icBtn("emoji","smile",t("Emoji"),"bare quiet",19)}${B("send",icon("arrow-up",20,2.5),"send",t("Send"),blocked() ? "disabled" : "")}${icBtn("more","plus",t("More"),"bare quiet add",20)}</div>`
  return '<div class="writeArea ' + (inPublic() ? "" : "restricted") + '">' + writerScope() + keyboard + '</div>'
}

function player() {
  const paused = room.phase === "paused" && ui.lane !== "lounge" ? eventLine(icon("pause",15) + t("Paused. You can still chat outside the story.")) : ""
  const badge = unreadNotice()
  return shell(playerHeader() + paused, timeline() + badge, writer(),"player")
}

function unreadNotice() {
  const latest = room.entries.filter(e => (e.channel === "lounge" || e.channel === "private") && e.speaker !== room.me).reverse()
    .find(e => !ui.mark.has(e.id) && (e.channel !== ui.lane || e.channel === "private" && privateParty(e) !== ui.target))
  if (!latest) return ""
  const action = latest.channel === "lounge" ? "lounge" : "thread:" + privateParty(latest)
  return B(action,icon(latest.channel === "private" ? "lock" : "message-circle",13) + t("New messages") + arrow(),"journalPrompt")
}
