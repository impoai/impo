"use strict"

const symbols = ["🙂","😏","🥲","😳","😠","🧐","🤫","😮","🤔","🙃","😊","😭","👀","👍","🙏","🤝","❤️","💔","🫂","🌿","🌧️","🌙","🕯️","🗝️"]
const back = () => minor("back",t("Cancel"))
const panel = (title, content, footer = "") => sheet("",t(title),content,footer)
const isPublicEntry = e => e.channel === "scene" || e.channel === "arrival"
const publicEntries = () => room.entries.filter(isPublicEntry)

function profile(c) {
  const npc = c.mode !== "seat" && !room?.players.includes(c.id)
  const last = room && publicEntries().filter(e => e.speaker === c.id).at(-1)
  const desc = c.about || c.role
  let body = `<div class="profileHero">${room ? face(c,96) : portrait(c.face,96,c.name)}<h2>${esc(c.name)}</h2><div>${esc(c.role)} · ${npc ? t("AI character") : esc(person(c.id))}</div><p>${esc(desc)}</p></div>`
  const audition = room?.voices?.find(v => v.id === c.id)
  if (room?.me) {
    body += group(activeBook() ? info("map-pin",t("Location"),atScene(c.id) ? esc(placeName()) : t("Elsewhere")) : "",
      audition ? voiceRow(audition) : "")
  }
  if (last) body += kicker(t("Last thing you heard")) + '<p class="fine">' + esc(last.text) + '</p>'
  const buttons = canInteract() && c.id !== room.me && inReach(c.id) ?
    minor("whisper:" + c.id,icon("lock",16) + t("Speak privately")) + primary("target:" + c.id,t("Public @%1",c.name)) :
    primary("back",t("Back"))
  return panel("Character profile",body,buttons)
}

function targetPanel() {
  const members = room.players.filter(id => id !== room.me).map(role)
  const show = (header, list) => list.length ? listTitle(t(header)) + group(...list.map(c =>
    row((inReach(c.id) ? "target:" : "profile:") + c.id,face(c,36),esc(c.name),esc(room.players.includes(c.id) ? person(c.id) : c.role),
      (atScene(c.id) ? "" : tag(t("Elsewhere"),"soft")) + (inReach(c.id) ? icon("arrow-up-right",16) : "")))) : ""
  return panel("Talk to someone",hint(t("An @ is heard by everyone here. Private messages go only to the person you choose.")) +
    show("Players",members) + show("Characters",actors()) +
    (current().roles.some(c => c.id !== room.me && inReach(c.id)) ? "" : note("map-pin",t("You are alone here. Change location to find someone."))),
    minor("move",t("Change location")) + primary("write",t("Act")))
}

function whisper(c) {
  if (!inReach(c.id)) return panel("Private conversation",note("map-pin",t("%1 has left the scene.",c.name)),primary("back",t("Back")))
  return panel("Talk one on one?",`<div class="privateArt">${human(t("You"),0,58)}${icon("lock",21)}${face(c,58)}</div>` +
    group(info("map-pin",esc(placeName()),t("Other players can keep talking.")),
      info("lock",t("Only you and %1",c.name),t("Private lines stay out of the public scene and narration."))) +
      note("info",t("You can retell it later in your own words.")),back() + primary("thread:" + c.id,t("Speak privately")))
}

function ideas() {
  const choices = room.choices.map((txt,i) => row("idea:" + i,human(String(i+1),i+1,30),esc(txt),"",icon("arrow-up-right",16)))
  return panel("What do you want to do?",hint(t("Pick an action or use your own words.")) +
    (choices.length ? group(...choices) : "") + kicker(t("Other ways to play")) +
    group(row("at","users",t("Talk to someone")),row("move","map-pin",t("Change location"),esc(placeName())),
          row("lounge","message-circle",t("Chat with friends offstage"),t("Characters cannot hear this."))) +
    note("eye",t("Others see what happens in the scene.")),minor("write",t("Write my own")) + goButton("continue",t("Continue story"),blocked()))
}

function speakerMode() {
  return panel("Choose how to speak",group(row("write","lightbulb",t("Act"),t("Describe what you want to do.")),
    row("at","users",t("Mention"),t("Everyone here can hear")),row("hint","book-open",t("Ask the director"),t("Only you")),
    row("lounge","message-circle",t("Offstage chat"),t("Players only"))))
}

function more() {
  return panel("More",group(
    canInteract() ? row("move","map-pin",t("Change location"),esc(placeName())) : "",
    row("journal","book-open",t("My notebook")), row("identity","user",t("My role"),esc(senderName(room.me))),
    row("roster","users",t("Players and settings")),row("album","image",t("Scene art")),
    row("voice","volume-2",t("Voice settings")),row("lounge","message-circle",t("Offstage chat"),t("Players only"))))
}

function movement() {
  return panel("Change location",group(...current().places.map((name,i) => row(i === room.scene ? "noop" : "place:" + i,"map-pin",
    esc(name),"",i === room.scene ? tag(t("Here")) : arrow()))) + note("info",t("Only you move. The others can keep playing here.")))
}

function roster() {
  const host = room.host && room.phase !== "ended"
  const controls = []
  if (host) {
    controls.push(toggle("admission",room.allowLate,t("Allow late arrivals"),t("Open roles stay available until someone joins.")))
    if (room.phase !== "lobby") controls.push(row(room.phase === "paused" ? "resume" : "pause",room.phase === "paused" ? "play" : "pause",
      t(room.phase === "paused" ? "Resume for everyone" : "Pause for everyone")))
    if (room.players.length > 1) controls.push(row("handoff","user-check",t("Transfer host role")))
    controls.push(row("finish","archive",t("End this play"),"",arrow(),"alert"))
  }
  return shell(topBar(t("Players and settings"),"back",host ? icBtn("invite","user-plus",t("Invite friends")) : ""),
    scroller(mini() + listTitle(t("Players"),tag(numbered(room.players.length))) + crewRows() +
      listTitle(t("Played by AI")) + group(...actors().map(c => row("profile:" + c.id,face(c,34),esc(c.name),esc(c.role)))) +
      kicker(t("Story")) + group(row("identity","user",t("My role")),row("journal","book-open",t("My notebook")),
        row("voice","volume-2",t("Voice settings")),row("album","image",t("Scene art")),
        row("lounge","message-circle",t("Offstage chat"),t("Players only"))) +
      (host ? kicker(t("Host controls")) + group(...controls) : "") + note("lock",t("Your role stays yours for the rest of this play.")),"roster"),
    sticky(minor("exit",t("My story Circles")) + primary("return",t("Return to story"))))
}

function journal() {
  const own = ui.tab === "mine"
  const list = own ? room.entries.filter(e => ["private","personal","hint"].includes(e.channel)) : publicEntries()
  const events = list.map(e => {
    const place = own ? t(e.channel === "private" ? "Private" : e.channel === "hint" ? "Director" : "Only you") : esc(current().places[e.at])
    return B("event:" + e.id,'<small>' + place + '</small>' + line(esc(senderName(e.speaker)),esc(snippet(e.text,76)),arrow()),"eventItem")
  })
  const memory = own ? '<div class="memory">' + kicker(icon("lock",13) + t("Only you")) + readable(room.brief) +
    (canInteract() ? '<div>' + link("retell",t("Retell something"),"share") + '</div>' : "") + '</div>' : ""
  return shell(topBar(t("My notebook"),"back",icBtn("album","image",t("Scene art"))),scroller(
    '<div class="segmented">' + pill("tab:notes",t("Scenes"),!own) + pill("tab:mine",t("Personal"),own) + '</div>' +
    memory + listTitle(esc(current().chapter),tag(esc(placeName()))) + (events.length ? events.join("") : hint(t("Your notes will appear here.")))),
    sticky(primary("return",t("Return to story"))))
}

function eventPanel(id) {
  const e = room.entries.find(item => item.id === id)
  if (!e) return ""
  const peer = e.channel === "private" && privateParty(e)
  const title = esc(senderName(e.speaker)) + " · " + esc(current().places[e.at])
  return sheet("",title,'<p class="lead">' + readable(e.text) + '</p>' +
    (isScene(e) && e.channel !== "personal" ? "" : note("lock",t("Only you"))),
    (peer ? minor("thread:" + peer,t("Private conversation")) : "") +
    (canInteract() && !["arrival","scene"].includes(e.channel) ? primary("retell",t("Retell something")) : primary("back",t("Done"))))
}

function artView() {
  const key = ui.album || imageKey()
  const b = current()
  const prints = [...new Set([imageKey(),b.id])]
  return shell(topBar(t("Scene art")),scroller(art(key,"photoPrint") +
    `<div class="caption"><b>${esc(key === "room" ? b.chapter : b.title)}</b><br><small>${esc(b.places[0])} · ${esc(b.time)}</small></div>` +
    '<div class="flex">' + prints.map(k => B("print:" + k,art(k),"thumb " + (k === key ? "chosenThumb" : ""),b.title)).join("") + '</div>'))
}

function recap() {
  const b = current()
  const recent = publicEntries().filter(e => e.speaker === "story").slice(-3)
  const again = state.pilot && room.host
  return shell(topBar(t("Story recap"),"exit"),scroller(
    '<div class="thumbstrip">' + [...new Set([b.id,imageKey()])].map(id => art(id)).join("") + '</div>' +
    tag(t("This play is archived.")) + '<h1>' + esc(b.title) + '</h1>' +
    recent.map(e => '<p>' + readable(e.text) + '</p>').join("") +
    group(row("return","history",t("Read this play")),row("journal","book-open",t("My notebook")),row("voice","headphones",t("Voice settings"))),"recap"),
    sticky(primary(again ? "replay" : "exit",t(again ? "Play again in this Circle" : "My story Circles"))))
}
function activeSheet() {
  if (!ui.panel) return ""
  const [action,id] = ui.panel.split(":")
  switch (action) {
    case "invite": return inviteSheet()
    case "about": return panel("About this story",mini() + group(info("book-open",esc(current().chapter),esc(current().places[0] + " · " + current().time)),
      info("users",capacity(current()),t("Chinese"))) + note("info",t("Stories are in Chinese. You can play alone or invite friends.")),primary("back",t("Done")))
    case "people": return panel("Roles you can play",group(...roles().map(c => info(humanSeat(c,36),esc(c.name),esc(c.role)))),primary("back",t("Done")))
    case "ideas": return ideas()
    case "mode": return speakerMode()
    case "more": return more()
    case "at": return targetPanel()
    case "profile": return profile(role(id))
    case "whisper": return whisper(role(id))
    case "move": return movement()
    case "event": return eventPanel(id)
    case "voice": return voices()
    case "place": return panel("Go somewhere else?",mini(current(),esc(current().places[Number(id)])) +
      note("map-pin",t("Only you move. The others can keep playing here.")),back() + goButton("go:" + id,t("Enter %1",current().places[Number(id)]),blocked()))
    case "retell": return panel("Retell something",fieldBlock(t("Retell in your own words · Everyone here"),"reveal",ui.messages.get("share:" + room.id + ":" + room.scene) || "",4) +
      note("users",t("Share your words with everyone here?")),back() + goButton("reveal",t("Share in this scene"),blocked()))
    case "emoji": return panel("Emoji",'<div class="emojiGrid">' + symbols.map((glyph,i) => B("symbol:" + i,glyph)).join("") + '</div>')
    case "handoff": return panel("Transfer host role",group(...room.players.filter(p => p !== room.me).map(p =>
      row("holder:" + p,face(role(p),40),esc(person(p)),esc(senderName(p))))) + note("shield-check",t("Only the story host changes. Circle ownership and player roles stay the same.")))
    case "holder": return panel("Transfer host role",group(info(face(role(id),40),esc(person(id)),esc(senderName(id)))) +
      note("info",t("They can start, pause or end the story for everyone.")),back() + goButton("transfer:" + id,t("Confirm transfer"),blocked()))
    case "finish": return panel("End this play for everyone?",mini() + hint(t("Everyone can still read their own scenes.")),
      (room.phase === "playing" ? minor("pause",t("Just pause")) : back()) + goButton("end",t("End and keep the story"),blocked()))
    case "narrator": return narratorPanel()
    case "speed": return speedPanel()
    default: return ""
  }
}
