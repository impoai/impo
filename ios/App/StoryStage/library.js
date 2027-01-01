"use strict"

function detail(incoming = false) {
  const b = current()
  const heading = incoming ? t("Circle invitation") : t("Story details")
  const people = actors()
  const players = roles(b)
  const empty = incoming && !room.available.length
  const intro = incoming ? note("users", t("%1 people joined %2", room.players.length, circleName())) : ""
  const start = incoming ? (empty ? t("No open roles") : t("Choose your role")) : state.pilot ? t("Choose my role") : t("Join with a code")
  return shell(topBar(heading, incoming ? "exit" : "back",icBtn("about","info",t("About this story"))),
    scroller(`<div class="detailHero">${art(b.id)}<div><h1>${esc(b.title)}</h1><div class="flex">${icon("users",15)} ${capacity(b)}　·　${t("%1 AI characters",people.length)}　·　${t("Chinese")}</div></div></div>` +
      '<p class="lead">' + esc(b.summary) + '</p>' + intro + listTitle(t("Roles you can play")) +
      '<div class="flex roleTags">' + players.slice(0,ui.expanded ? players.length : 3).map(c => tag(esc(c.name),"seatTag")).join("") +
      (players.length > 3 && !ui.expanded ? link("expand","+" + (players.length-3)) : "") + '</div>' +
      listTitle(t("Characters")) + '<div class="castTiles">' + people.map(c => B("profile:" + c.id,
        portrait(c.face,51,c.name) + '<b>' + esc(c.name) + '</b><small>' + esc(snippet(c.role,7)) + '</small>')).join("") + '</div>' +
      note("book-open",t("Start at %1. Pause anytime. Your choices shape the story.",b.places[0]))),
    sticky(goButton(!incoming && !state.pilot ? "joinCode" : "roles",start,empty)))
}

function seatView() {
  const guest = !!room
  const rows = roles()
  const chosen = role(ui.seat)
  const available = c => !guest || room.available.includes(c.id)
  const selected = chosen && available(chosen)
  const pick = rows.map(c => {
    const owner = !available(c) ? (room.players.includes(c.id) ? person(c.id) : t("Played by AI")) : ""
    const sub = esc(c.role) + (c.mode === "either" ? " · " + t("AI if unclaimed") : "")
    return B("seat:" + c.id,humanSeat(c,44) + line(esc(c.name), sub, owner ? tag(esc(owner),"soft") : tick(c === chosen)),
      "slot " + (c === chosen && !owner ? "chosen " : "") + (owner ? "occupied" : ""), "", owner ? "disabled" : `aria-pressed="${c === chosen}"`)
  })
  const more = rows.length > 3 && !ui.expanded && !rows.slice(3).includes(chosen) && rows.slice(0,3).some(available)
  return shell(topBar(t(guest ? "Join this play" : "Choose a role")),scroller(mini() +
    listTitle(t("Who do you want to play?"),tag(t(guest ? "Guest view" : "Host view"))) + '<div class="stackV">' +
    (more ? pick.slice(0,3).join("") + link("expand",t("More roles"),"chevron-down") : pick.join("")) + '</div>' +
    aiStrip() + note("lock",t("Other players see your role. Your private background unlocks when you join."))),
    sticky(goButton(guest ? "join" : "setup",guest && selected ? t("Join as %1",chosen.name) :
      guest ? t("Choose a role") : t("Next · Create a story Circle"),!selected || blocked())))
}

function identity() {
  const c = role(room.me)
  return shell(topBar(t("My role"),"return"),scroller(
    `<div class="ownRole">${humanSeat(c,66)}<h1>${esc(c.name)}</h1><p>${esc(c.role)}</p>${tag(icon("lock",13) + t("Only you"))}</div>` +
    listTitle(t("What you remember")) + group('<p class="roleNote">' + readable(room.brief) + '</p>') +
    listTitle(t("Where the story starts")) + mini(current(),esc(current().places[0]) + " · " + esc(current().time)) +
    note("info",t("You decide whether to share your memories."))),
    sticky(primary("return",room.phase === "lobby" ? t("Lobby") : t("Enter %1",placeName()))))
}

function crewRows(collapsed = false) {
  const available = roles().filter(c => !room.players.includes(c.id) && (room.phase === "lobby" || c.mode === "seat" && room.allowLate && room.phase !== "ended"))
  const people = room.players.map(id => {
    const c = role(id)
    return row(id === room.me ? "identity" : "profile:" + id, face(c,38), esc(person(id)) + " · " + esc(c.name),
      room.phase !== "lobby" && room.phase !== "ended" ? t(room.here.includes(id) ? "In the scene" : "Elsewhere") : "",
      id === room.hostRole ? tag(t("Host")) : tag(t("Joined"),"soft"))
  })
  const hidden = collapsed ? Math.max(0, available.length - Math.max(0, 3 - people.length)) : 0
  const open = available.slice(0,available.length - hidden).map(c => {
    const plus = '<span class="emptyAvatar">' + icon("plus",19) + '</span>'
    const desc = c.mode === "either" ? t("AI if unclaimed") : t("Can stay open")
    return room.host ? row("invite",plus,esc(c.name),desc) : info(plus,esc(c.name),desc)
  })
  return group(...people,...open,hidden ? row("expand","chevron-down",t("More roles"),"",tag("+" + hidden)) : "")
}

function lobby() {
  const b = current()
  const full = room.players.length > 1
  const solo = ui.page === "solo"
  const members = room.host ? link("invite",t("Invite"),"user-plus") : ""
  const top = topBar(t("Getting ready"),solo ? "back" : "exit",room.host ?
    icBtn("invite","user-plus",t("Invite members")) : icBtn("roster","users",t("Players")))
  const controls = room.host ? (solo ? group(toggle("admission",room.allowLate,t("Allow late arrivals"),
    t("Open roles stay available until someone joins."))) : note("clock",t(full ? "You can start now. Others can check their roles." : "Friends choose a role when they join. You can also start alone."))) :
    note("clock",t("Waiting for the host to start."))
  const footer = room.host ? full || solo ? goButton("begin",t(full ? "Start the story" : "Start on my own"),blocked()) :
    minor("solo",t("Start on my own")) + primary("invite",t("Invite friends")) : primary("identity",t("My role"))
  return shell(top,scroller(
    B("roster",art(b.id) + `<div><small>${esc(b.places[0])} · ${esc(b.time)}</small><h2>${esc(circleName())}</h2></div>`,"waitingHero") +
    listTitle(full || !room.host ? t("%1 joined",room.players.length) : t("Invite friends to play"), members) + crewRows(!ui.expanded) + aiStrip() +
    controls + '<div class="flex center lobbyLinks">' + link("roster",t("Story settings"),"settings") + link("lounge",t("Offstage chat"),"message-circle") + '</div>'),
    sticky(footer))
}

function inviteSheet() {
  return panel("Invite friends",mini(current()),state.invited ? back() :
    goButton("confirmInvite",t("Send to “%1”",state.ownerName),blocked()))
}
