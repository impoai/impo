"use strict"
const avatarColors=[['#f9d6a7','#90432c'],['#e6d5f8','#553e7b'],['#bfdee8','#20516a'],['#c3e5c0','#185531'],['#ffdab4','#7d3826']]
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))
function icon(name,n=19,w=1.9,fill='none'){
  const glyph=icons[name]||icons['circle']
  return `<svg class="ic" width="${n}" height="${n}" viewBox="0 0 24 24" fill="${fill}" stroke="currentColor" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${glyph}</svg>`
}
const solid=(id,n=18)=>icon(id,n,1.7,'currentColor')

const impoMark=(n=42)=>`<span class="impomark" style="--sz:${n}px" aria-hidden="true"></span>`

function portrait(n,size=38,name=''){
  if(!n||n>15)return human(name,0,size)
  const j=n>12?n-13:n-1
  const bg=n>12?`var(--art-estate-cast) ${j*50}% center/300% 100%`:`var(--art-faces) ${(j%4)*100/3}% ${Math.floor(j/4)*50}%/400% 300%`
  return `<span class="portrait" style="--sz:${size}px;background:${bg} no-repeat" aria-hidden="true"></span>`
}
function human(name,ix=0,n=38){
  const colors=avatarColors[ix%5]||avatarColors[0]
  return `<span class="portrait initial" style="--sz:${n}px;color:${colors[1]};background:${colors[0]}" aria-hidden="true">${esc(Array.from(name).at(-1))}</span>`
}

const line=(title,sub='',right='',cls='')=>`<span class="rowtext ${cls}"><b>${title}</b>${sub?`<small>${sub}</small>`:''}</span>${right}`
function B(act,html,cls='',label='',extra=''){
  return `<button type="button" class="${cls}" data-act="${esc(act)}" ${label?`aria-label="${esc(label)}" title="${esc(label)}"`:''} ${extra}>${html}</button>`
}
const icBtn=(act,id,label,cls='round',n=20)=>B(act,icon(id,n,2),cls,label)
const primary=(act,label,extra='')=>B(act,label,'major '+extra)
const minor=(act,label,extra='')=>B(act,label,'minor '+extra)
const pill=(act,label,on=false,extra='')=>B(act,label,'chip '+(on?'selected ':'')+extra,'',`aria-pressed="${on}"`)
const arrow=()=>icon('chevron-right',16)
const chatButton=()=>B("close",icon("chevron-left",16,2.4)+"<span>"+t("Return to chat")+"</span>","backToChat")
const prevBtn=(id='back')=>icBtn(id,'arrow-left',t('Back'))
const closeBtn=(id='back')=>icBtn(id,'x',t('Close'),'round',18)
const moreBtn=(act='about')=>icBtn(act,'ellipsis',t('More'))
const topBar=(title,back='back',tail='',sub='')=>`<div class="topbar"><div>${back?prevBtn(back):''}</div><div class="topLabel"><strong>${title}</strong>${sub?`<small>${sub}</small>`:''}</div><div>${tail}</div></div>`
const field=(key,value='',hint='',cls='',attrs='')=>`<input class="${cls}" data-field="${key}" value="${esc(value)}" placeholder="${esc(hint)}" aria-label="${esc(hint||key)}" ${attrs}>`
const fieldBlock=(label,key,val,rows=2)=>`<label class="editfield"><span>${label}</span>${rows===1?field(key,val,label,'field','maxlength="60"'):`<textarea class="field" data-field="${key}" rows="${rows}" maxlength="380">${esc(val)}</textarea>`}</label>`
const row=(act,ico,title,sub='',tail=arrow(),cls='')=>B(act,(ico?.startsWith('<')?ico:ico?icon(ico,20):'')+line(title,sub,tail),'row '+cls)
const tag=(s,cls='')=>`<span class="tag ${cls}">${s}</span>`
const group=(...rows)=>'<div class="group">'+rows.join('')+'</div>'
const kicker=t=>'<h4 class="kicker">'+t+'</h4>'
const hint=t=>'<p class="explain">'+t+'</p>'
const note=(ico,txt,cls='')=>`<div class="asideNote ${cls}">${icon(ico,16)}<span>${txt}</span></div>`
const tick=on=>`<span class="tick ${on?'yes':''}">${on?icon('check',14,3):''}</span>`
const toggle=(key,on,title,desc='',disabled=false)=>B('switch:'+key,line(title,desc,`<span class="toggle ${on?'on':''}" aria-hidden="true"></span>`),'row switchrow','',`role="switch" aria-checked="${on}"${disabled?" disabled":""}`)
const sticky=(html,cls='')=>`<div class="sticky ${cls}">${html}</div>`
const scroller=(html,cls='')=>`<div class="yscroll ${cls}">${html}</div>`
const shell=(header,body,foot='',cls='')=>`<div class="page ${cls}">${header}${body}${foot}</div>`

const listTitle=(label,extra='')=>`<div class="listTitle"><strong>${label}</strong>${extra}</div>`
const sheet=(base,title,content,cta='',close='back',cls='')=>base+`<div class="shade"><button class="veil" data-act="${close}" aria-label="${t('Close')}"></button><section class="sheet ${cls}" role="dialog" aria-modal="true" aria-label="${esc(title)}"><span class="handle"></span><div class="sheethead"><h2>${title}</h2>${closeBtn(close)}</div>${scroller(content,'sheetBody')}${cta?sticky(cta,'sheetbottom'):''}</section></div>`
const noticeBox=(title,body,ico,extras='')=>`<div class="empty"><span>${icon(ico,36,1.65)}</span><h2>${title}</h2><p>${body}</p>${extras}</div>`
const stage = document.getElementById("stage")
let state = { books: [], runs: [], circles: {}, loading: true, contacts: [], invited: [] }
let room = null
const ui = {
  page: "shelf", panel: "", stack: [], overlay: [], filter: "", search: "", book: "", seat: "", expanded: false,
  name: "", late: true, replay: "", selected: new Set(), lane: "act", target: "", tab: "notes", album: "",
  messages: new Map(), outbox: null, lastAck: "", mark: new Map()
}
function t(key, ...values) {
  const lang = state.language || "en"
  const index = /^(zh-Hant|zh-TW|zh-HK)/i.test(lang) ? 1 : /^zh/i.test(lang) ? 0 :
    /^ja/i.test(lang) ? 2 : /^ko/i.test(lang) ? 3 : /^es/i.test(lang) ? 4 : -1
  const text = words[key]?.[index] ?? key
  return text.replace(/%([1-9])/g, (_, n) => esc(values[n - 1] ?? ""))
}
function send(action, fields = {}) {
  window.webkit.messageHandlers.story.postMessage(JSON.stringify({
    action, id: room?.id, scene: room?.scene, beat: room?.beat, ...fields
  }))
}
const blocked = () => state.busy || state.waiting || state.offline || !!room?.pending.length
const current = () => room?.book ?? state.books.find(b => b.id === ui.book) ?? state.books[0]
const circleName = () => state.circles[room.ownerId] || room.book.title
const roles = (book = current()) => book.roles.filter(c => c.mode !== "actor").sort((a, b) => Number(a.mode === "either") - Number(b.mode === "either"))
const actors = (book = current()) => book.roles.filter(c => c.mode !== "seat" && !room?.players.includes(c.id)).sort((a, b) => a.face - b.face)
const role = id => current()?.roles.find(c => c.id === id)
const person = id => id === room?.me ? t("You") : room?.names?.[id] || role(id)?.name || t("Player")
const humanSeat = (c, size) => human(c.name, Math.max(0, roles().indexOf(c)), size)
const face = (c, size) => room?.players.includes(c.id) || c.mode === "seat" ? human(person(c.id), Math.max(0, roles().indexOf(c)), size) : portrait(c.face, size, c.name)
const castFaces = (book, size = 29) => '<span class="stack">' + actors(book).map(c => portrait(c.face, size, c.name)).join("") + '</span>'
const art = (key, cls = "", book = null) => {
  const remote = coverAttribute(book ?? (room?.book.id === key ? room.book : state.books.find(b => b.id === key)))
  if (remote) return `<span class="art ${cls}" ${remote} aria-hidden="true"></span>`
  const id = /^(estate|photo|sea|dragon|lantern|orbit|room|wedding|boxing|bus|forest|scale|stage)$/.test(key) ? key : "impo"
  return `<span class="art ${cls}" style="background-image:var(--art-${id})" aria-hidden="true"></span>`
}
const imageKey = () => current().id === "estate" ? "room" : current().id
const mini = (book = current(), sub = "", extra = "") => `<div class="storyMini">${art(book.id, "miniCover")}${line(esc(book.title), sub || esc(book.tags.slice(0, 2).join(" · ")) + "　" + t("%1 AI characters", actors(book).length))}${extra}</div>`
const link = (action, text, glyph = "") => B(action, (glyph ? icon(glyph, 16) : "") + text, "link")
const info = (ico, text, sub, extra = "") => `<div class="row">${ico?.startsWith("<") ? ico : icon(ico, 20)}${line(text, sub, extra)}</div>`
const goButton = (action, text, disabled = false) => B(action, text, "major", "", disabled || state.busy ? "disabled" : "")
const loadMark = () => '<span class="spin" role="status" aria-label="' + t("Loading…") + '"></span>'
const placeName = () => current().places[room?.scene ?? 0]
const liveNames = () => room.here.filter(id => id !== room.me).map(id => role(id)?.name).filter(Boolean)
const numbered = n => t("%1 players", n)
const capacity = book => t("1–%1 players", roles(book).length)
const aiStrip = () => `<div class="aiStrip">${castFaces(current(), 30)}${line(t("Played by AI"), esc(actors().map(c => c.name).join("、")))}</div>`
const readable = text => esc(text).replaceAll("\n", "<br>")
const snippet = (text, limit = 34) => Array.from(text).length > limit ? Array.from(text).slice(0, limit).join("") + "…" : text
const activeBook = () => room && room.me && room.phase !== "lobby"
const laneTitle = () => ui.lane === "private" ? t("Private · %1", role(ui.target)?.name) : ui.lane === "hint" ? t("Ask the director") : ui.lane === "lounge" ? t("Offstage chat") : esc(circleName())
