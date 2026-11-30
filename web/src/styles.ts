// Product composition and rich-content styles share the Astryx theme tokens.
// Keep fallback focus styles in the reset layer. Unlayered rules override
// Astryx's component layers, including the outline reset on inner editors.
// The fallback ring uses Astryx's focus tokens and is drawn inside the element:
// an outside ring is cut off by every scrolling container (side nav, lists).
export const styles = `
@layer reset {
  :where(:focus-visible){outline:var(--focus-outline-width) var(--focus-outline-style) var(--focus-outline-color);outline-offset:calc(-1 * var(--focus-outline-width))}
}
@layer reset {
*{box-sizing:border-box}html,body,#root{height:100%;margin:0}body{background:var(--color-background-body);color:var(--color-text-primary);font-family:var(--font-family-body)}button,a,input,select,textarea{-webkit-tap-highlight-color:transparent}button{cursor:pointer}a:where(:not(.astryx-button)){color:var(--color-text-accent);text-underline-offset:.2em}p,h1,h2,h3,ul{margin:0}h1,h2,h3{font-family:var(--font-family-heading);font-weight:var(--font-weight-medium)}h1{font-size:var(--impo-title-size);line-height:1.13;letter-spacing:-.035em}h2{font-size:var(--impo-section-size);line-height:1.22;letter-spacing:-.025em}h3{font-size:19px;line-height:1.3;letter-spacing:-.015em}p{line-height:1.55}small{font-size:.8rem;color:var(--color-text-secondary);line-height:1.5}svg{width:1.2em;height:1.2em;flex-shrink:0}img{max-width:100%}
}
.grow{flex:1;min-width:0}.muted{color:var(--color-text-secondary)}.eyebrow{font-size:var(--impo-eyebrow-size);line-height:1.5;text-transform:uppercase;letter-spacing:.115em;font-weight:600;color:var(--color-text-secondary)}.lede{max-width:65ch;color:var(--color-text-secondary);font-size:16px;line-height:1.55}
/* Sidebar geometry follows the live Manus rail; Astryx owns navigation states. */
/* The sidebar scrolls, so rings are drawn inside the items instead of being cut at its edges. */
.sidebar{display:flex;flex-direction:column;width:100%;height:100%;min-height:0;overflow:hidden;--focus-outline-offset:calc(-1 * var(--focus-outline-width))}
.sidebar-heading{display:flex;align-items:center;justify-content:space-between;flex-shrink:0;height:32px;margin-bottom:12px}.sidebar-heading .brand{padding-inline:var(--spacing-2);font-size:19px}.sidebar-heading[data-collapsed]{flex-direction:column;height:auto;gap:4px;justify-content:center}.sidebar-heading[data-collapsed] .brand{padding:0;justify-content:center}
.brand{display:flex;align-items:center;gap:var(--spacing-2);font-family:var(--font-family-heading);font-size:var(--impo-brand-size);font-weight:var(--font-weight-medium);letter-spacing:0;text-decoration:none;line-height:var(--spacing-6)}
.brand-mark{display:grid;place-items:center;width:30px;height:30px;flex-shrink:0;border-radius:25%;background:#F8F7EF}.brand .brand-mark .impo-mark{width:14px;height:22px}
.nav-links{overflow-y:auto;min-height:0;gap:30px}.nav-eyebrow{padding:0 var(--spacing-3) var(--spacing-1)}
.rewind-mark{display:block;flex-shrink:0;object-fit:contain}.astryx-button img.rewind-mark{width:28px;height:28px;max-width:none}
.navigation-icon{width:var(--impo-nav-icon-size);height:var(--impo-nav-icon-size);color:var(--impo-navigation-icon,var(--color-icon-secondary))}
.impo-shell.impo-shell{background:light-dark(#EAE7E0,#121614)}.impo-shell .astryx-app-shell-sidenav{background:var(--impo-sidebar);box-shadow:none;padding:12px 8px;transition:width .2s ease}.sidebar-collapse,.sidebar-icon-button{display:inline-grid;place-items:center;flex-shrink:0;border:0;background:none;padding:0;color:var(--color-text-secondary);cursor:pointer}.sidebar-collapse{width:28px;height:28px;border-radius:6px}.sidebar-collapse svg{width:16px;height:16px}.sidebar-icon-button{width:38px;height:36px;border-radius:8px}.sidebar-icon-button svg{width:18px;height:18px}.sidebar-collapse:hover,.sidebar-icon-button:hover{background:var(--impo-nav-hover);color:var(--color-text-primary)}.sidebar-icon-button[aria-current=page]{background:var(--color-accent-muted);color:var(--color-text-primary)}.sidebar-nav{display:flex;flex-direction:column;flex-shrink:0;padding-top:8px}.sidebar-group{display:flex;flex-direction:column;gap:2px}.sidebar-group+.sidebar-group{margin-top:12px}.sidebar-group-title{padding:4px 12px;font-size:14px;letter-spacing:-.01em;color:var(--color-text-secondary)}.sidebar-divider{width:100%;margin:0 0 4px;border:0;border-top:var(--impo-line) solid var(--color-border)}.sidebar-item{position:relative;display:flex;align-items:center;gap:12px;width:100%;height:36px;padding:0 12px;border:0;border-radius:6px;background:none;color:var(--color-text-secondary);font:inherit;font-size:14px;text-align:start;text-decoration:none;cursor:pointer}.sidebar-item:hover{background:var(--impo-nav-hover);color:var(--color-text-primary)}.sidebar-item[aria-current=page]{background:var(--color-accent-muted);color:var(--color-text-primary)}.sidebar-item[aria-current=page]::before{content:"";position:absolute;left:0;top:6px;bottom:6px;width:2px;border-radius:2px;background:var(--color-accent)}.sidebar-item[data-collapsed]{justify-content:center;padding:0}.sidebar-item-icon{position:relative;display:inline-flex;justify-content:center;width:20px;flex-shrink:0}.sidebar-item-icon svg{width:18px;height:18px}.sidebar-item[aria-current=page] .sidebar-item-icon svg{color:var(--color-accent)}.sidebar-item-dot{position:absolute;top:-2px;right:-2px;width:6px;height:6px;border-radius:50%;background:var(--impo-unread-red);box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}.sidebar-item-count{position:absolute;top:-6px;right:-9px;min-width:15px;height:15px;padding:0 4px;border-radius:8px;background:var(--impo-unread-red);color:#fff;font-size:10px;font-weight:var(--font-weight-semibold,600);line-height:15px;text-align:center;box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}.sidebar-item-label{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.sidebar-item-end{margin-left:auto;display:inline-flex}.sidebar .sidebar-conversations{margin-top:12px}.sidebar-spacer{flex:1}.sidebar>.sidebar-bottom{display:flex;flex-direction:column;gap:12px;padding-top:8px}.sidebar>.sidebar-bottom[data-collapsed]{align-items:center;gap:4px}.sidebar-backdrop{display:none}.impo-shell #astryx-app-shell-main{background:var(--color-background-body)}@media(min-width:960px){.impo-shell #astryx-app-shell-main{height:calc(100% - 24px);margin:12px 12px 12px 0;border-radius:4px}}@media(min-width:768px) and (max-width:959px){.impo-shell .astryx-app-shell-sidenav{position:fixed;inset-block:0;left:0;z-index:50;width:min(360px,calc(100vw - 16px))!important;background:light-dark(#EAE7E0,#121614);transform:translateX(-100%);transition:transform .2s ease-out}.impo-shell[data-drawer=open] .astryx-app-shell-sidenav{transform:none;box-shadow:0 10px 30px #0000002e}.sidebar-backdrop{display:block;position:fixed;inset:0;z-index:49;background:#00000080}}.sidebar-conversations{display:flex;flex-direction:column;flex:1;min-height:0}.sidebar-conversations-header{display:flex;align-items:center;gap:var(--spacing-1);padding:var(--spacing-1) var(--spacing-2) var(--spacing-1) var(--spacing-3);border-radius:8px;cursor:pointer;user-select:none;flex-shrink:0}.sidebar-conversations-heading{font-size:14px;letter-spacing:-.01em;color:var(--color-text-secondary);transition:color .15s}.sidebar-conversations-header:hover .sidebar-conversations-heading{color:var(--color-text-primary)}.sidebar-conversations-icon-button{display:inline-grid;place-items:center;width:24px;height:24px;border:0;border-radius:6px;background:none;padding:0;color:var(--color-text-secondary);cursor:pointer}.sidebar-conversations-icon-button:hover{background:var(--color-background-hover,light-dark(#0000000a,#ffffff0f));color:var(--color-text-primary)}.sidebar-conversations-icon-button svg{width:16px;height:16px}.sidebar-conversations-new{margin-left:auto}.sidebar-conversations-chevron{width:14px!important;height:14px!important;transition:transform .2s}.sidebar-conversations-chevron[data-expanded=true]{transform:rotate(90deg)}.sidebar-conversations-body{flex:1;min-height:0;overflow-y:auto;overflow-x:hidden}.sidebar-conversations-list{list-style:none;margin:var(--spacing-1) 0 0;padding:0 0 var(--spacing-6);display:flex;flex-direction:column;min-width:0}.sidebar-conversation{display:flex;flex-direction:column;gap:2px;padding:6px var(--spacing-2) 6px var(--spacing-3);border-radius:6px;color:inherit;text-decoration:none;min-width:0}.sidebar-conversation:hover{background:var(--color-background-hover,light-dark(#0000000a,#ffffff0f))}.sidebar-conversation[aria-current=page]{background:var(--color-background-selected,light-dark(#0000000f,#ffffff17))}.sidebar-conversation-line{display:flex;align-items:center;gap:var(--spacing-2);min-width:0}.sidebar-conversation-icon{width:16px;height:16px;flex-shrink:0;color:var(--color-text-secondary)}.sidebar-conversation-trigger{width:12px;height:12px;flex-shrink:0;color:var(--color-text-secondary);opacity:.6}.sidebar-conversation-time{padding-left:24px;font-size:11px;color:var(--color-text-secondary);white-space:nowrap}.sidebar-conversation-title{position:relative;flex:1;min-width:0;overflow:hidden;font-size:15px;letter-spacing:-.01em;line-height:1.35}.sidebar-conversation-title-static{display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.sidebar-conversation-title-moving{position:absolute;top:0;left:0;display:block;width:max-content;white-space:nowrap;opacity:0;pointer-events:none;transform:translate3d(0,0,0)}.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-static{opacity:0;transition:opacity .1s cubic-bezier(.7,0,.84,0) .45s}.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-moving{opacity:1;transform:translate3d(var(--title-shift),0,0);transition:opacity .1s cubic-bezier(.16,1,.3,1) .45s,transform var(--title-scroll-duration) linear .45s;will-change:transform}@media (prefers-reduced-motion:reduce){.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-static{opacity:1;transition:none}.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-moving{opacity:0;transform:none;transition:none}}.sidebar-conversation-skeleton{display:flex;align-items:center;gap:var(--spacing-2);padding:6px var(--spacing-2) 6px var(--spacing-3)}.sidebar-conversation-skeleton span{height:14px;border-radius:4px;background:light-dark(#0000000f,#ffffff17)}.sidebar-conversation-skeleton span:first-child{flex:1;max-width:70%}.sidebar-conversation-skeleton span:last-child{width:48px;height:11px}.sidebar-conversations-note{padding:var(--spacing-2) var(--spacing-3);font-size:12px;color:var(--color-text-secondary)}.sidebar-conversations-note button{border:0;background:none;padding:0;color:inherit;text-decoration:underline;cursor:pointer;font:inherit}.sidebar-conversations-end{height:4px;flex-shrink:0}.sidebar-bottom{margin-top:auto;flex-shrink:0}.share-preview{position:relative;max-height:280px;overflow:hidden;padding:20px 24px;border:var(--impo-line) solid var(--color-border);border-radius:14px;background:var(--color-background-muted)}.share-preview::after{content:"";position:absolute;inset:auto 0 0;height:56px;background:linear-gradient(transparent,var(--color-background-muted))}.share-globe{width:18px;height:18px}.share-targets{padding:4px 0}.share-target{display:flex;flex-direction:column;align-items:center;gap:8px;border:0;background:none;color:var(--color-text-primary);font:inherit;font-size:13px;cursor:pointer}.share-target:disabled{opacity:.5;cursor:default}.share-target-icon{display:grid;place-items:center;width:52px;height:52px;border-radius:50%;background:var(--color-background-muted)}.share-target:hover:not(:disabled) .share-target-icon{background:var(--impo-nav-hover)}.share-target-icon svg{width:20px;height:20px}.share-url{overflow-wrap:anywhere}.shared-reply{max-width:720px;margin:0 auto;padding:32px 20px 48px;display:flex;flex-direction:column;gap:28px;min-height:100vh}.shared-reply-brand{display:inline-flex;align-items:center;gap:8px;font-weight:600;color:var(--color-text-primary);text-decoration:none}.shared-reply-title{font-size:26px;line-height:1.25;letter-spacing:-.02em;margin:0}.shared-image{max-width:100%;border-radius:12px;border:var(--impo-line) solid var(--color-border)}.shared-file{display:inline-block;padding:10px 14px;border-radius:10px;background:var(--color-background-muted);color:var(--color-text-primary);text-decoration:none}.shared-link-title{overflow-wrap:anywhere}.shared-reply-footer{margin-top:auto;padding-top:24px;border-top:var(--impo-line) solid var(--color-border);font-size:13px}.shared-reply-footer a{color:var(--color-text-secondary)}.sidebar-account{display:flex;align-items:center;gap:4px;min-height:40px;padding-left:8px}.sidebar-account-name{flex:1;min-width:0;margin-left:6px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-nav-text-size);color:var(--color-text-secondary)}.account-avatar{flex-shrink:0;border-radius:50%;object-fit:cover}.account-avatar-initial{display:inline-grid;place-items:center;background:var(--color-accent);color:var(--color-background-surface,#fff);font-weight:600;line-height:1}.account-avatar-initial svg{width:60%;height:60%}.sidebar-account-photo{display:inline-grid;place-items:center;height:36px}.sidebar-bottom>.astryx-button{font-size:var(--impo-nav-text-size)}
.top-bar-spacer{width:44px;height:44px;flex-shrink:0}.top-bar{position:sticky;top:0;z-index:3;background:var(--color-background-body);height:var(--impo-toolbar-height);min-height:var(--impo-toolbar-height);flex-shrink:0;padding:var(--spacing-3) 28px;border-bottom:var(--impo-line) solid var(--color-border)}
.top-bar-title{position:absolute;inset-inline:120px;top:0;bottom:0;pointer-events:none;min-width:0}.top-bar-title>*{pointer-events:auto}
.top-bar-title h1,.top-bar-title b{min-width:0;font-family:var(--font-family-body);font-size:15px;line-height:1.4;font-weight:550;letter-spacing:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.top-bar-title small{font-size:var(--impo-meta-size);white-space:nowrap}
.top-bar .astryx-button svg{width:20px;height:20px}
.top-bar-trailing{min-width:var(--impo-control-height)}
.page-title{font-size:var(--impo-page-title-size);line-height:1.13;letter-spacing:-.035em;max-width:520px}
.row{display:flex;align-self:flex-start;width:auto;max-width:100%;min-height:60px;padding:var(--spacing-3);border:0;border-radius:var(--radius-element);background:transparent;color:var(--color-text-primary);font:inherit;text-align:left;text-decoration:none;cursor:pointer;transition:background-color var(--duration-fast) var(--ease-standard)}.row:hover{background:var(--color-overlay-hover)}.row:active{background:var(--color-overlay-pressed)}
.row-inner{width:100%;min-width:0}.row-title{font-size:var(--impo-row-title-size);line-height:1.4;font-weight:var(--font-weight-medium);overflow-wrap:anywhere}.row-detail{font-size:var(--impo-meta-size);line-height:1.5;color:var(--color-text-secondary)}.row-icon{width:20px;height:20px;color:var(--color-icon-secondary)}.row-chevron{width:16px;height:16px;color:var(--color-icon-secondary)}
.surface{width:100%;padding:var(--spacing-5);background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);box-shadow:var(--shadow-low)}.surface.tinted{background:var(--color-background-muted)}
.status{color:var(--color-accent);min-width:0;font-size:var(--impo-meta-size);font-weight:500}.status::before{content:"";display:inline-block;width:6px;height:6px;border-radius:50%;background:currentColor;margin-inline-end:var(--spacing-2);vertical-align:middle}.status.attention{color:var(--impo-status)}
.rule{width:100%;border:0;border-top:var(--impo-line) solid var(--color-border)}
.mobile-download-platform{flex:1 1 calc(var(--spacing-10) * 5);min-width:0;text-align:center}
.mobile-download-qr{display:block;width:calc(var(--spacing-10) * 5);max-width:100%;aspect-ratio:1;border-radius:var(--radius-element)}
.mobile-download-url{max-width:100%;overflow-wrap:anywhere;user-select:text}
.computer-permission-guide{padding-top:var(--spacing-5);border-top:var(--impo-line) solid var(--color-border)}
.computer-permission-guide h4{margin:0;font-size:var(--font-size-md);font-weight:var(--font-weight-medium)}
.computer-permission-figure{margin:0;padding:var(--spacing-4);border-radius:var(--radius-container);background:var(--color-background-muted);overflow:hidden}
.computer-permission-demo{display:block;width:100%;height:auto;max-height:calc(var(--spacing-10) * 5);overflow:visible}
.computer-permission-demo .permission-demo-mark{width:var(--spacing-4);height:var(--spacing-8);overflow:visible}
.permission-demo-mark .impo-mark{width:100%;height:100%;overflow:visible}
.permission-demo-window,.permission-demo-app{fill:var(--color-background-surface);stroke:var(--color-border);stroke-width:1}
.permission-demo-dot{fill:var(--color-icon-tertiary,var(--color-icon-secondary))}
.permission-demo-subtitle{fill:var(--color-text-secondary);font-size:var(--impo-meta-size)}
.permission-demo-title{fill:var(--color-text-primary);font-size:var(--impo-message-text-size);font-weight:var(--font-weight-medium)}
.permission-demo-label{fill:var(--color-text-primary);font-size:var(--impo-nav-text-size)}
.permission-demo-row{fill:var(--color-background-muted);stroke:var(--color-border);stroke-width:1}
.permission-demo-toggle{fill:var(--color-background-neutral,var(--color-border))}
.permission-demo-toggle-on{fill:var(--color-background-green);animation:permission-demo-enable 4.8s ease both}
.permission-demo-thumb{fill:var(--color-background-surface);animation:permission-demo-toggle 4.8s cubic-bezier(.22,1,.36,1) both}
.permission-demo-path{fill:none;stroke:var(--color-border-strong,var(--color-text-secondary));stroke-width:2;stroke-dasharray:4 5}
.permission-demo-pointer{fill:var(--color-text-primary);stroke:var(--color-background-surface);stroke-width:1.5}
.permission-demo-drag{animation:permission-demo-drag 4.8s cubic-bezier(.22,1,.36,1) both}
.permission-demo-destination{animation:permission-demo-arrive 4.8s ease both}
.computer-guide-drag-source{cursor:grab}.computer-guide-drag-source:active{cursor:grabbing}
.computer-guide-drag-source .impo-mark{width:var(--spacing-4);height:var(--spacing-6)}
/* Translations below use the illustration's SVG viewBox coordinates. */
@keyframes permission-demo-drag{0%,15%{transform:translate(0,0);opacity:1}42%,52%{transform:translate(128px,28px) scale(.8);opacity:1}60%,100%{transform:translate(128px,28px) scale(.8);opacity:0}}
@keyframes permission-demo-arrive{0%,48%{opacity:0}58%,100%{opacity:1}}
@keyframes permission-demo-enable{0%,68%{opacity:0}78%,100%{opacity:1}}
@keyframes permission-demo-toggle{0%,68%{transform:translateX(0)}78%,100%{transform:translateX(14px)}}
@media(prefers-reduced-motion:reduce){.computer-permission-demo *{animation:none!important}.permission-demo-drag{opacity:0}.permission-demo-thumb{transform:translateX(14px)}}
#astryx-app-shell-main{display:flex;flex-direction:column}.fixture-banner{flex-shrink:0}.page{flex-shrink:0;max-width:var(--impo-column-width);margin:0 auto;padding:34px 40px;width:100%;gap:24px}.page-heading{margin:5px 0 16px}
.chip{display:inline-block;padding:0 var(--spacing-2);margin-inline-end:var(--spacing-1);border-radius:999px;border:var(--impo-line) solid var(--color-border);font-size:var(--impo-meta-size);line-height:1.7;white-space:nowrap;vertical-align:middle}.chip.error{color:#c0392b;border-color:#c0392b}.chip.warn{color:#b26a00;border-color:#b26a00}.chip.ok{color:#1e7f4f;border-color:#1e7f4f}
.timeline{list-style:none;margin:0;padding:0;width:100%}.timeline li{display:grid;grid-template-columns:9ch minmax(0,1fr);gap:var(--spacing-3);padding:var(--spacing-2) var(--spacing-2);border-bottom:var(--impo-line) solid var(--color-border);font-size:var(--impo-caption-size)}.timeline li.error{background:rgba(235,77,77,.08)}.timeline li.warn{background:rgba(178,106,0,.08)}.timeline .dot{display:inline-block;width:.5em;height:.5em;border-radius:50%;margin-inline-end:var(--spacing-2);background:var(--color-text-secondary);vertical-align:middle}.timeline .dot.temporal{background:#5b5fc7}.legend .dot{display:inline-block;width:.5em;height:.5em;border-radius:50%;margin-inline:var(--spacing-2) var(--spacing-1);background:var(--color-text-secondary);vertical-align:middle}.legend .dot.temporal{background:#5b5fc7}.crumbs{font-size:var(--impo-caption-size);color:var(--color-text-secondary)}.crumbs button{border:0;background:none;padding:0;font:inherit;color:inherit;text-decoration:underline;cursor:pointer}
.detail{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;overflow-wrap:anywhere;color:var(--color-text-secondary);font-size:var(--impo-meta-size)}.mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;overflow-wrap:anywhere}.prototype{margin:0;font-family:ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--impo-meta-size)}.muted{color:var(--color-text-secondary)}
.facts{display:grid;grid-template-columns:max-content minmax(0,1fr);gap:var(--spacing-1) var(--spacing-4);margin:0;font-size:var(--impo-caption-size)}.facts dt{color:var(--color-text-secondary)}.facts dd{margin:0;overflow-wrap:anywhere}
.checkbox{display:inline-flex;align-items:center;gap:var(--spacing-2);font-size:var(--impo-caption-size)}.list-row{padding:var(--spacing-5) 0;border-bottom:var(--impo-line) solid var(--color-border);width:100%;color:inherit}.excerpt{display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}.notice{padding:var(--spacing-3) var(--spacing-4);background:var(--color-accent-muted);border-radius:var(--radius-element);font-size:.85rem}.notice p{flex:1}.error{background:var(--color-error-muted);color:var(--color-text-error,var(--color-error))}.loading{align-items:center;color:var(--color-text-secondary)}.pulse{width:.6rem;height:.6rem;border-radius:50%;background:var(--color-accent);animation:pulse 1.4s ease-in-out infinite}.empty{width:100%;padding:60px 8px 35px;gap:22px;text-align:left}.empty-icon{width:40px;height:40px;margin-bottom:10px;color:var(--color-icon-secondary)}
.empty>.impo-mark{width:24px;height:40px;margin-bottom:10px}.empty>p{max-width:350px;color:var(--color-text-secondary)}.empty h2{font-size:29px;max-width:250px}.suggestions{justify-content:center;margin-top:var(--spacing-4)}.suggestions button{font-size:.8rem}.chat-page{flex:1;height:auto;min-height:0}
.chat-layout{flex:1;min-height:0}
/* Gadgets: a featured surface, study rows, the concept stage and strip, and a centred removal card. */
.gadget-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:var(--spacing-4)}.gadget-list>li{display:flex;flex-direction:column;min-width:0}.gadget-card{max-width:640px;gap:var(--spacing-4);border-radius:28px;padding:19px}.gadget-card h2{font-size:23px;overflow-wrap:anywhere}.gadget-card small{font-size:var(--impo-meta-size)}
.gadget-tile{width:106px;height:106px;flex-shrink:0;display:grid;place-items:center;background:var(--color-background-muted);color:var(--color-icon-secondary)}.gadget-tile svg{width:36px;height:36px}.gadget-tile.large{width:190px;height:190px;box-shadow:0 20px 30px #29352a20}.gadget-tile.large svg{width:64px;height:64px}
.gadget-stage{height:190px;align-items:center;justify-content:center;background:radial-gradient(ellipse at 50% 77%,light-dark(#b6c3a751,#455b3b50),transparent 64%)}.gadget-stage img{height:210px;width:240px;object-fit:contain;filter:drop-shadow(0 20px 15px #29352a20)}.gadget-stage.small-stage{height:180px}
.gadget-concepts{width:100%;align-items:flex-end}.gadget-concepts>*{flex:1;min-width:0;align-items:center}.gadget-concepts img{width:100%;height:85px;object-fit:contain}.gadget-concepts small{color:var(--color-text-primary)}
.gadget-tabs{align-self:flex-start}.gadget-chat-bar{flex-shrink:0;width:100%;max-width:var(--impo-column-width);margin:0 auto;padding:var(--spacing-4) 40px 0}.gadget-handoff-icon{width:52px;height:52px;color:var(--color-icon-primary)}
.gadget-setup-handoff{border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-surface)}
.gadget-pairing-copy{flex:1 1 calc(var(--spacing-10) * 6);min-width:0}
.gadget-pairing-qr{width:calc(var(--spacing-10) * 3);max-width:100%;align-self:center}
.gadget-pairing-qr img{width:100%;height:auto;border-radius:var(--radius-element)}
.gadget-pairing-qr small{text-align:center}
@media(max-width:767px){.gadget-pairing-qr{display:none}}
.gadget-project{margin:0;min-width:0}
.gadget-project img{display:block;width:100%;height:auto;border-radius:var(--radius-container)}
.gadget-project h4{margin:0;font-size:var(--font-size-base);font-weight:var(--font-weight-medium)}
.rewind-browser-notice{border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-surface)}
.rewind-browser-notice h2{font-size:var(--font-size-lg)}
.gadget-confirmation{width:100%;max-width:470px;align-self:center;margin-top:40px;padding:26px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);border-radius:28px;box-shadow:var(--shadow-med,var(--shadow-low))}.gadget-confirmation h2{font-size:27px;overflow-wrap:anywhere}.gadget-confirmation p{line-height:1.7}.gadget-confirmation-icon{width:32px;height:32px;color:var(--color-icon-primary)}
@media(max-width:767px){.gadget-chat-bar{padding:var(--spacing-3) var(--spacing-4) 0}.gadget-tile{width:80px;height:80px}.gadget-confirmation{margin-top:var(--spacing-4)}}
/* Gadget Live: the orb breathes with whichever voice is active; lanes show what the gadget and the agent are doing. */
.live-page{gap:var(--spacing-5)}.live-stage{width:100%;padding:var(--spacing-5) 0 var(--spacing-2);text-align:center}.live-stage>small{min-height:1.2em}
.live-orb{display:block;width:168px;height:168px;border-radius:50%;background:radial-gradient(circle at 35% 30%,color-mix(in srgb,var(--color-accent) 25%,white),var(--color-accent) 55%,color-mix(in srgb,var(--color-accent) 70%,black));box-shadow:0 10px 40px color-mix(in srgb,var(--color-accent) 35%,transparent);transition:transform .08s linear,filter .3s,box-shadow .3s}
.live-orb[data-phase=connecting],.live-orb[data-phase=ended]{filter:grayscale(1) opacity(.45)}
.live-orb[data-phase=thinking]{background:conic-gradient(from 0deg,var(--color-accent),color-mix(in srgb,var(--color-accent) 40%,#9a6bff),color-mix(in srgb,var(--color-accent) 40%,#3dd6c4),var(--color-accent));animation:live-spin 1.4s linear infinite}
.live-orb[data-phase=speaking]{background:radial-gradient(circle at 40% 35%,white,color-mix(in srgb,var(--color-accent) 30%,white) 45%,var(--color-accent));box-shadow:0 10px 50px color-mix(in srgb,var(--color-accent) 60%,transparent)}
.live-orb[data-phase=acting]{outline:4px solid var(--color-warning,#d9822b);outline-offset:10px;animation:live-pulse .9s ease-in-out infinite}
@keyframes live-spin{to{transform:rotate(360deg)}}@keyframes live-pulse{50%{outline-color:transparent}}
@media(prefers-reduced-motion:reduce){.live-orb{animation:none!important;transition:none}}
.live-caption{min-height:3em;max-width:560px;margin:0 auto;font-size:17px;line-height:1.45}
.live-lanes{width:100%}.live-lanes>*{flex:1 1 240px;min-width:0}.live-lane{padding:var(--spacing-3) var(--spacing-4);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);font-size:var(--impo-caption-size);min-height:62px;overflow-wrap:anywhere}
.live-lane>small{text-transform:uppercase;letter-spacing:.04em;font-weight:var(--font-weight-medium)}.live-lane.gadget>small{color:var(--color-warning,#d9822b)}.live-lane.agent>small{color:var(--color-accent)}
.live-feed{list-style:none;margin:0;padding:0;width:100%;display:flex;flex-direction:column;gap:var(--spacing-2);font-size:var(--impo-caption-size)}.live-feed li{display:grid;grid-template-columns:64px minmax(0,1fr);gap:var(--spacing-2);align-items:baseline}.live-feed li>small{text-transform:uppercase;letter-spacing:.04em;font-weight:var(--font-weight-medium);color:var(--color-text-secondary)}.live-feed li.gadget>small{color:var(--color-warning,#d9822b)}.live-feed li.agent>small{color:var(--color-accent)}.live-feed li>span{white-space:pre-wrap;overflow-wrap:anywhere}
.live-tools{width:100%;font-size:var(--impo-meta-size)}.live-tool{color:var(--color-text-secondary);overflow-wrap:anywhere}.live-tool.failed{color:var(--color-text-error,var(--color-error))}
/* Yoga supplies numeric geometry; Astryx owns controls and theme tokens. */
/* A widget sits in the answer's flow at the text's width: no frame, title or Full screen (contracts/reply-parts.md). */
.widget{min-width:0;width:100%}
.generated-summary{font-size:var(--impo-caption-size);color:var(--color-text-secondary);overflow-wrap:anywhere}
.generated-viewport{overflow:auto;min-width:0;overscroll-behavior:contain;padding:var(--spacing-1)}
.generated-viewport:focus-visible{outline:var(--spacing-1) solid var(--color-accent);outline-offset:calc(-1 * var(--spacing-1))}
.generated-canvas{position:relative;min-width:0;width:100%;flex-shrink:0}
.generated-node{min-width:0;min-height:0}
.generated-measurement{position:fixed;inset-inline-end:100%;inset-block-start:0;visibility:hidden;pointer-events:none;contain:layout style}
.generated-measured-content{min-width:0}
.generated-text{white-space:pre-wrap;overflow-wrap:anywhere;min-width:0}.generated-text-h1,.generated-text-h2,.generated-text-h3{font-family:var(--font-family-heading);font-size:var(--font-size-xl);line-height:var(--impo-heading-leading)}
.generated-text-h4,.generated-text-h5{font-weight:var(--font-weight-medium)}.generated-text-caption{font-size:var(--impo-caption-size);color:var(--color-text-secondary)}
.generated-game{display:block;width:100%;border:0;flex-shrink:0;border-radius:var(--radius-element);background:var(--color-background-surface)}
/* Personal browser: the Live View is provider content; watching mode blocks direct input. */
.browser-card{min-width:0;width:100%;padding:var(--spacing-5);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-surface);box-shadow:var(--shadow-low)}
.browser-card h3{font-size:var(--impo-message-text-size);font-weight:var(--font-weight-medium)}
.browser-card-icon{flex-shrink:0;width:var(--spacing-10);height:var(--spacing-10);border-radius:var(--radius-element);background:var(--color-background-muted);color:var(--color-icon-primary)}
.browser-card-icon svg,.browser-placeholder{width:var(--spacing-5);height:var(--spacing-5)}
.browser-card-preview{display:block;width:100%;height:calc(var(--spacing-10) * 4.6);object-fit:cover;object-position:top;border-radius:var(--radius-element)}
.browser-body{min-height:0}
.browser-stage{position:relative;width:100%;height:min(calc(94dvh - var(--spacing-10) * 9),calc(var(--spacing-10) * 18));min-height:calc(var(--spacing-10) * 6);border-radius:var(--radius-container);background:var(--color-background-muted);overflow:hidden;color:var(--color-text-secondary)}
.browser-placeholder{width:var(--spacing-10);height:var(--spacing-10);color:var(--color-icon-secondary)}
.browser-live-view{display:block;width:100%;height:100%;border:0;background:var(--color-background-muted)}
.browser-stage[data-watching] .browser-live-view{pointer-events:none}
/* Rebyte's virtual list owns scrolling; the composer keeps its existing region. */
.virtual-chat-layout{overflow:hidden;flex:1;min-height:0}
/* Study chat: a 720px reading column (widened from 640px on 2026-10-21), 22px between items, the composer in a 766px column. */
.top-bar-title .agent-mark,.top-bar-title .personal-agent-avatar{width:24px;height:24px}
.chat-welcome{width:100%;max-width:calc(var(--impo-reading-width) + 80px);margin-inline:auto;padding:54px 40px 30px;overflow-y:auto}.chat-welcome .row{min-height:44px}
.brand-mark.chat-welcome-mark{width:54px;height:54px;border-radius:25%}.brand-mark.chat-welcome-mark .impo-mark{width:24px;height:40px}
.code-heading .copy-button,.attachment>.astryx-button{min-width:28px;min-height:28px;height:28px}.code-heading .copy-button{width:28px;padding:0}
.file-card-icon{width:32px;height:32px;color:var(--color-icon-primary)}.file-card h3{font-size:19px;overflow-wrap:anywhere}
.brand-mark.agent-mark{width:24px;height:24px;border-radius:28%;border:var(--impo-line) solid var(--impo-edge)}.brand-mark.agent-mark .impo-mark{width:11px;height:18px}
.chat-history-region{flex:1;min-height:0;overflow:auto}
.virtual-history{position:relative;height:100%;min-height:0}
.cml-root{position:relative;height:100%;width:100%;overflow:hidden}
.cml-root>[data-virtuoso-scroller]{overflow-x:hidden}
.cml-sticky-overlay{position:absolute;inset-inline:0;z-index:2;pointer-events:none}
.cml-sticky-overlay>*{pointer-events:auto}.cml-sticky-top{top:0}.cml-sticky-bottom{bottom:0}
.chat-content-width{width:100%;max-width:var(--impo-reading-width);margin-inline:auto}
.virtual-message-row{max-width:calc(var(--impo-reading-width) + 80px);padding:22px 40px 0;min-width:0}
.virtual-message-row[data-last-message]{padding-block-end:30px}
.message-day{justify-content:center;color:var(--color-text-secondary);font-size:11px;line-height:1.5;font-weight:400;padding-block-end:22px;user-select:none}
.message-day time{white-space:nowrap}
.message-day.new-messages{color:var(--color-text-accent);font-weight:500}.new-messages::before,.new-messages::after{content:"";flex:1;height:var(--impo-line);background:color-mix(in srgb,var(--color-accent) 40%,transparent)}
/* Gadget conversation (contracts/gadget-conversation.md): events and Live sessions are muted lines; spoken words carry a caption. */
.virtual-message-row[data-quiet]{padding-block-start:0;min-height:1px}
.gadget-event::before,.gadget-event::after{content:"";flex:1;height:var(--impo-line);background:var(--color-border)}
.gadget-event span{text-align:center;overflow-wrap:anywhere}
.gadget-live{min-width:0;padding-block-end:22px}
.message-day.gadget-live-toggle{display:flex;align-items:center;gap:var(--spacing-1);align-self:center;padding:var(--spacing-1) var(--spacing-2);border:0;border-radius:var(--radius-element);background:none;cursor:pointer;font:inherit;font-size:11px}
.gadget-live-toggle:hover{color:var(--color-text-primary)}
.gadget-live-toggle svg{width:12px;height:12px;transition:transform var(--duration-fast) ease-out}
.gadget-live-toggle[aria-expanded="true"] svg{transform:rotate(90deg)}
.gadget-live-transcript{align-self:center;width:100%;max-width:520px;padding:var(--spacing-3) var(--spacing-4);border-radius:var(--radius-element);background:var(--color-background-muted);color:var(--color-text-secondary);font-size:13px;line-height:1.5}
.gadget-live-transcript p{white-space:pre-wrap;overflow-wrap:anywhere;user-select:text}
.gadget-caption{color:var(--color-text-secondary);font-size:11px;line-height:1.5}
.gadget-caption svg{width:12px;height:12px;flex-shrink:0}
.message.agent .gadget-caption{margin-block-start:-14px}
.chat-composer-dock{flex-shrink:0;padding:10px 32px 24px;background:var(--color-background-body)}
.chat-composer-dock>.chat-content-width{max-width:var(--impo-composer-width)}
.history-jump{position:absolute;inset-inline:0;bottom:var(--spacing-3);pointer-events:none;z-index:2}
.history-jump>button{pointer-events:auto;border-radius:var(--radius-full);border:var(--impo-line) solid var(--color-border);background:var(--color-background-surface)}
@media(max-width:767px){.virtual-message-row{padding-inline:var(--spacing-4)}}

.message{max-width:100%;min-width:0}
.message.user{align-self:flex-end;max-width:90%}
.message.agent{align-self:stretch}
.message-main{min-width:0;flex:1}
.message-body,.markdown{min-width:0}
.message-selection{white-space:pre-wrap;overflow-wrap:anywhere;user-select:text}
@media (pointer:coarse){[data-message-context-menu] .message-body,[data-message-context-menu] .user-text{user-select:none;-webkit-touch-callout:none}}
/* With a mouse, message text selects like page text; a right click on a selection keeps the browser's menu.
   Astryx ContextMenu sets user-select:none on its trigger with a raised specificity, so this needs !important. */
@media (pointer:fine){[data-message-context-menu]{-webkit-user-select:text!important;user-select:text!important}}
/* The reader's own words (contracts/family.md, Own message colour): the green bubble holds only the words; files follow under it, trailing. */
.message.user .message-body{align-items:flex-end}
.message.user .user-text{max-width:100%;background:var(--impo-own-bubble);color:var(--impo-on-own-bubble);border-radius:21px 21px 5px 21px;padding:13px 17px}
.message.user .message-body{position:relative}
.outgoing-sending{position:absolute;inset-inline-end:100%;bottom:17px;margin-inline-end:var(--spacing-2);display:flex;color:var(--color-text-secondary);pointer-events:none}
.outgoing-spinner{display:block;width:14px;height:14px;border-radius:50%;border:2px solid currentColor;border-inline-end-color:transparent;animation:live-spin .9s linear infinite}
@media (prefers-reduced-motion:reduce){.outgoing-spinner{animation:none;opacity:.6}}
.message[aria-busy=true] .message-actions{visibility:hidden}
.message.user .user-text::selection{background:color-mix(in srgb,var(--impo-on-own-bubble) 30%,transparent)}
/* Someone else's message (contracts/family.md, Others' messages on the left): 36 px picture, 8 px, then the name, 4 px and a card-coloured bubble whose small corner points at the picture. */
.message.other{align-self:flex-start;max-width:calc(100% - 40px)}
.message.other>.message-main{gap:4px}
.message.other .message-body{align-items:flex-start}
.message.other .user-text{max-width:100%;background:var(--color-background-surface);border-radius:21px;border-start-start-radius:5px;padding:13px 17px}
.message-face{width:36px;height:36px;color:var(--color-icon-secondary)}.message-face svg{width:18px;height:18px}
.user-text{white-space:pre-wrap;overflow-wrap:anywhere;font-size:14px;line-height:1.55;user-select:text}
.message.agent>.message-main{gap:22px}
.message-author{display:block;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:12px;line-height:16px;color:var(--color-text-secondary)}
.message-actions{min-height:var(--impo-control-height);color:var(--color-text-secondary);transition:opacity var(--duration-fast) ease-out}
.message-actions time{font-size:var(--impo-meta-size);color:var(--color-text-secondary)}
.copy-action{min-width:0;max-width:100%}
.copy-button{flex-shrink:0}
.copy-button svg{width:var(--spacing-4);height:var(--spacing-4)}
.copy-error{font-size:var(--impo-caption-size);overflow-wrap:anywhere}
.reply-actions{min-width:0}.reply-actions>.message-actions{margin-inline-start:calc(var(--spacing-2) * -1)}
.reply-action{flex-shrink:0;color:var(--color-text-secondary)}
.reply-action svg{width:var(--spacing-4);height:var(--spacing-4)}
/* While a reply loads or plays, its Read aloud button is the one stop button on screen (contracts/message-actions.md): the selected circle, forest fill with a white icon. Auto read on uses the same circle. */
.astryx-button.reply-action.reading,.astryx-button.reply-action.reading:hover,.astryx-button.auto-read-switch[aria-pressed=true],.astryx-button.auto-read-switch[aria-pressed=true]:hover{background-color:var(--color-accent);color:var(--color-on-accent);border-radius:999px;--_button-radius:999px}
.auto-read{position:relative;display:inline-flex;flex-shrink:0}
.auto-read-notice{position:absolute;top:calc(100% + 6px);right:0;z-index:40;padding:6px 10px;border-radius:8px;background:var(--color-text-primary);color:var(--color-background-body);font-size:var(--impo-caption-size);line-height:1.4;white-space:nowrap;pointer-events:none;box-shadow:0 4px 14px #0000002e}
.reply-action.chosen svg{fill:currentColor}
.reply-notice{font-size:var(--impo-caption-size);color:var(--color-text-secondary)}
.branch-header{padding:24px 16px 8px}.branch-header .branch-source{align-self:flex-start;margin-inline-start:-8px;color:var(--color-text-secondary);font-size:var(--impo-caption-size)}.branch-summary{color:var(--color-text-secondary)}.branch-summary p{margin:0}
.usage-line{font-family:var(--font-family-code);font-size:11px;line-height:1.4;color:var(--color-text-secondary);font-variant-numeric:tabular-nums;overflow-wrap:anywhere}
/* Debug mode's readout matches the iOS and Android overlays: white monospace on translucent black. */
.performance-overlay{position:fixed;z-index:2147483647;left:4px;top:50%;transform:translateY(-50%);margin:0;padding:3px 5px;border-radius:8px;background:rgba(0,0,0,.55);color:#fff;font-family:var(--font-family-code);font-size:10px;line-height:13px;font-variant-numeric:tabular-nums;white-space:pre;pointer-events:none;user-select:none}
.visually-hidden{position:absolute;width:var(--impo-line);height:var(--impo-line);padding:0;margin:calc(-1 * var(--impo-line));overflow:hidden;clip-path:inset(50%);white-space:nowrap;border:0}
.message-parts:empty{display:none}
.delivered-image-grid{display:flex;flex-wrap:wrap;gap:8px;align-items:flex-start}
.message.user .delivered-image-grid{justify-content:flex-end}
.message.user .file-card{max-inline-size:22.5rem}
.delivered-thumbnail{width:104px;height:104px;flex:0 0 104px}
.delivered-thumbnail-image{display:block;width:104px;height:104px;max-width:none;object-fit:cover}
.delivered-thumbnail-placeholder{width:104px;height:104px}
.composer-attachment-row{flex-wrap:nowrap;overflow-x:auto;max-width:100%;scrollbar-width:thin}
/* ⌘K command menu (contracts/family-everyday.md): a quiet panel high in the window; the search on top, then rows, then key hints. */
.command-palette{position:fixed;inset:14vh 0 auto;margin:0 auto;width:min(520px,calc(100vw - 32px));max-height:min(460px,72vh);padding:0;border:var(--impo-line) solid var(--color-border);border-radius:16px;background:var(--color-background-popover);color:var(--color-text-primary);box-shadow:0 28px 70px -18px light-dark(#1E302640,#000000A6),0 6px 18px light-dark(#1E30260F,#00000040);overflow:hidden}
.command-palette[open]{display:flex;flex-direction:column;opacity:1;transform:none;transition:opacity .16s cubic-bezier(.16,1,.3,1),transform .16s cubic-bezier(.16,1,.3,1)}
@starting-style{.command-palette[open]{opacity:0;transform:translateY(-6px) scale(.985)}}
.command-palette::backdrop{background:light-dark(#18241D26,#00000073);backdrop-filter:blur(2px)}
@media (prefers-reduced-motion:reduce){.command-palette[open]{transition:none}}
.command-search{display:flex;align-items:center;gap:var(--spacing-3);flex-shrink:0;height:56px;padding:0 var(--spacing-5);border-bottom:var(--impo-line) solid var(--color-border)}
.command-search-icon{width:18px;height:18px;flex-shrink:0;color:var(--color-icon-secondary)}
.command-input{flex:1;min-width:0;height:100%;padding:0;border:0;outline:0;background:none;color:inherit;font:inherit;font-size:17px;letter-spacing:-.01em}
.command-input::placeholder{color:var(--impo-text-tertiary)}
.command-body{flex:1;min-height:0;overflow-y:auto;padding:var(--spacing-2) 8px}
.command-group{margin:0;padding:8px 12px 6px;font-size:11px;font-weight:var(--font-weight-medium,500);letter-spacing:.06em;text-transform:uppercase;color:var(--impo-text-tertiary)}
.command-list{display:flex;flex-direction:column;gap:2px;margin:0;padding:0;list-style:none}
.command-option{display:flex;align-items:center;gap:var(--spacing-3);min-height:46px;padding:0 12px;border-radius:10px;cursor:pointer;user-select:none;transition:background-color 80ms linear}
.command-option[data-active]{background:var(--color-accent-muted)}
.command-picture{display:inline-flex;align-items:center;width:48px;flex-shrink:0}
.command-picture-mark{display:inline-grid;place-items:center;width:28px;height:28px;border-radius:50%;background:var(--color-background-muted);color:var(--color-icon-secondary)}
.command-option-title{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:15px;font-weight:var(--font-weight-medium,500);letter-spacing:-.01em}
.command-option-detail{flex-shrink:0;font-size:13px;color:var(--color-text-secondary);white-space:nowrap}
.command-option-end{display:inline-flex;align-items:center;gap:var(--spacing-2);flex-shrink:0;margin-left:auto}
.command-option-check{width:16px;height:16px;color:var(--color-accent)}
.command-empty{margin:0;padding:28px 12px;text-align:center;font-size:14px;color:var(--color-text-secondary)}
.command-footer{display:flex;align-items:center;gap:var(--spacing-5);flex-shrink:0;height:40px;padding:0 var(--spacing-5);border-top:var(--impo-line) solid var(--color-border);font-size:12px;color:var(--impo-text-tertiary)}
.command-footer span{display:inline-flex;align-items:center;gap:6px}
.command-footer kbd{display:inline-grid;place-items:center;min-width:20px;height:20px;margin-inline-end:-2px;padding:0 5px;border:var(--impo-line) solid var(--color-border);border-radius:5px;background:var(--color-background-muted);color:var(--color-text-secondary);font:inherit;font-size:11px;line-height:1}
@media (pointer:coarse){.command-footer{display:none}}
/* The @ mention list: a small menu just above the @, as wide as its longest row; the kind follows the name. */
.mention-menu{position:absolute;z-index:30;display:flex;flex-direction:column;width:max-content;min-width:180px;max-width:min(340px,100%);padding:4px;background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);border-radius:12px;box-shadow:0 12px 32px -8px light-dark(#1E302633,#00000080),0 2px 6px light-dark(#1E30260F,#00000033)}
.mention-choice{display:flex;align-items:center;gap:10px;min-height:36px;padding:0 12px 0 8px;border:0;border-radius:8px;background:none;color:var(--color-text-primary);font:inherit;font-size:14px;text-align:start;cursor:pointer}
.mention-choice:hover,.mention-choice[data-active]{background:var(--color-accent-muted)}
.mention-choice:focus-visible{outline:calc(var(--impo-line) * 2) solid var(--color-accent);outline-offset:-2px}
.mention-choice-icon{display:inline-grid;place-items:center;width:22px;height:22px;flex-shrink:0;color:var(--color-icon-secondary)}
.mention-choice-icon>svg{width:16px;height:16px}
.mention-choice-icon .personal-agent-avatar{width:22px;height:22px}
.mention-choice-name{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.mention-choice-detail{flex-shrink:0;font-size:12px;color:var(--impo-text-tertiary);white-space:nowrap}
@media (pointer:coarse){.mention-choice{min-height:44px}}
.composer-attachment-row>*{flex-shrink:0}
.composer-attachment-row>:first-child{margin-inline-start:auto}
.composer-thumbnail{position:relative;width:64px;height:64px;flex:0 0 64px;overflow:hidden;border-radius:12px;background:var(--color-background-muted);color:var(--color-icon-secondary)}
.composer-thumbnail>img{display:block;width:100%;height:100%;max-width:none;object-fit:cover}
.composer-thumbnail>.composer-thumbnail-state{position:absolute;inset:0;background:var(--color-overlay);color:var(--color-on-dark)}
.composer-thumbnail>.astryx-button.composer-thumbnail-remove{position:absolute;inset-block-start:4px;inset-inline-end:4px;width:28px;min-width:28px;height:28px;min-height:28px;padding:0;border-radius:50%;border-color:transparent;background-color:#0000008c;color:var(--color-on-dark)}
.composer-thumbnail>.astryx-button.composer-thumbnail-remove:hover{background-color:#000000b3}
.composer-thumbnail>.composer-thumbnail-remove svg{width:14px;height:14px}
.delivered-image-stage{flex:1;min-height:0;overflow:auto;display:flex;align-items:center;justify-content:center;touch-action:pan-y}
.delivered-image-stage.is-zoomed{align-items:flex-start;justify-content:flex-start;touch-action:pan-x pan-y}
.delivered-full-image{display:block;width:100%;height:100%;min-height:0;object-fit:contain}
.delivered-full-image.is-zoomed{width:200%;height:200%;max-width:none;flex:none;align-self:flex-start}
.message-status{color:var(--color-accent);font-size:12px;font-weight:500}.message-status small{font-size:12px;font-weight:500;color:inherit}
.status-dot{display:block;width:6px;height:6px;border-radius:50%;flex-shrink:0;background:currentColor}.status-dot.pulse{animation:pulse 1.4s ease-in-out infinite}
.message-status.attention{color:var(--impo-status)}
/* A dim band sweeps across the live activity line, then rests; same cycle on iOS and Android. */
.shimmer{-webkit-mask-image:linear-gradient(90deg,#000 40%,rgba(0,0,0,.35) 50%,#000 60%);mask-image:linear-gradient(90deg,#000 40%,rgba(0,0,0,.35) 50%,#000 60%);-webkit-mask-size:350% 100%;mask-size:350% 100%;-webkit-mask-position:0 0;mask-position:0 0;animation:shimmer 2.4s infinite}
@keyframes shimmer{0%{-webkit-mask-position:100% 0;mask-position:100% 0;animation-timing-function:ease-in-out}60%,100%{-webkit-mask-position:0 0;mask-position:0 0}}
.virtual-message-row>.message-status{padding-block-start:22px}
.device-request-title{font-size:19px}.connection-status{color:var(--color-text-secondary)}
.message .markdown{font-size:16px;line-height:1.7}
.markdown>*+*{margin-top:var(--spacing-4)}
.markdown :is(p,ul,ol,li,blockquote){font-size:inherit;line-height:inherit}
.markdown p{overflow-wrap:anywhere}
.markdown :is(h1,h2,h3,h4,h5,h6){font-family:var(--font-family-heading);font-weight:500;line-height:1.3;letter-spacing:-.015em;overflow-wrap:anywhere}
.markdown :is(h1,h2,h3,h4,h5,h6):not(:first-child){margin-top:21px}
.markdown h1{font-size:23px;line-height:1.22;letter-spacing:-.025em}
.markdown h2,.markdown h3{font-size:19px}
.markdown :is(h4,h5,h6){font-size:16px;font-weight:600;letter-spacing:0}
.markdown ul,.markdown ol{padding-inline-start:0;list-style-position:outside}
.markdown ul{list-style:disc}.markdown ol{list-style:decimal}
.markdown li{margin-inline-start:21px;padding:0 0 10px;overflow-wrap:anywhere}
.markdown li>:is(ul,ol){margin-top:var(--spacing-1)}
.markdown li>p+p{margin-top:var(--spacing-4)}
.markdown li::marker{color:var(--color-text-primary)}
.code-block{min-width:0;max-width:100%;overflow:hidden;--focus-outline-offset:calc(-1 * var(--focus-outline-width));border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);background:var(--color-background-surface)}
.code-heading{padding-inline:var(--spacing-4) var(--spacing-1);min-height:var(--impo-control-height);background:var(--color-background-muted);border-bottom:var(--impo-line) solid var(--color-border)}
.code-heading>small{font-family:var(--font-family-code);font-size:var(--impo-meta-size);overflow-wrap:anywhere}
.markdown pre{min-width:0;max-width:100%;overflow:auto;margin:0;padding:14px;font-size:12px;line-height:1.7;tab-size:2;overscroll-behavior-x:contain}
.markdown code{font-family:var(--font-family-code);font-size:var(--impo-code-size)}
.markdown :not(pre)>code{background:var(--color-background-muted);padding:var(--impo-line) var(--spacing-1);border-radius:var(--radius-inner);overflow-wrap:anywhere}
.table-scroll{max-width:100%;overflow-x:auto;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);background:var(--color-background-surface);overscroll-behavior-x:contain}
.markdown table{width:100%;border-collapse:collapse;font-size:var(--impo-caption-size)}
.markdown th,.markdown td{padding:var(--spacing-3) var(--spacing-4);border-bottom:var(--impo-line) solid var(--color-border);text-align:start;min-width:var(--impo-table-cell-width)}
.markdown th{background:var(--color-background-muted);font-weight:var(--font-weight-semibold)}
.markdown tr:last-child td{border-bottom:0}
.markdown blockquote{margin-inline:0;border-inline-start:var(--spacing-1) solid var(--impo-sage);padding-inline-start:var(--spacing-4);color:var(--color-text-secondary)}
.markdown blockquote>*+*{margin-top:var(--spacing-3)}
.markdown a{text-decoration:underline}
/* Reply parts (contracts/reply-parts.md): a quote's Copy sits in its top trailing corner. */
.markdown blockquote.copy-block{position:relative;padding-inline-end:36px}
.copy-block>.copy-action{position:absolute;top:0;inset-inline-end:0;margin:0}
.copy-block .copy-button{width:28px;min-width:28px;height:28px;min-height:28px;padding:0}
.copy-block .copy-error{position:absolute;top:100%;inset-inline-end:0;width:max-content;max-width:24ch;background:var(--color-background-body)}
.reply-chips{min-width:0}.reply-chips .astryx-button{max-width:100%;min-width:0;white-space:nowrap}
.reply-link{display:inline;margin:0;padding:0;border:0;background:none;font:inherit;line-height:inherit;text-align:inherit;color:var(--color-text-accent);text-decoration:underline;text-underline-offset:.2em;overflow-wrap:anywhere}
.markdown hr{border:0;border-top:var(--impo-line) solid var(--color-border);margin-block:var(--spacing-7)}
.katex-display{max-width:100%;overflow-x:auto;overflow-y:hidden;margin-block:.5em;padding-block:.5em}
.composer-region{min-width:0;background:var(--color-background-body)}
.composer-mode{padding-inline:var(--spacing-1);font-size:12px;color:var(--color-text-secondary)}
/* docs/composer.md: the + panel sits under the composer, equal tiles in one row (two rows at phone width); the camera preview fills the dialog. */
.attachment-panel{display:grid;grid-template-columns:repeat(auto-fit,minmax(112px,1fr));gap:var(--spacing-2)}
.composer-region{position:relative}
.composer-hold-area{min-width:0}
.composer-hold-area[data-mode=voice]{touch-action:none;-webkit-user-select:none;user-select:none}
.composer-input{position:relative}
.composer-key-hint{display:inline-block;vertical-align:bottom;color:var(--impo-text-tertiary);font-weight:var(--font-weight-normal,400);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;min-width:0;max-width:100%}
.composer-input>.composer-key-hint{position:absolute;inset-block-start:10px;inset-inline:var(--spacing-1);font-size:var(--impo-composer-text-size);line-height:var(--impo-composer-leading);pointer-events:none}
.composer-key{display:inline-block;margin-inline:.2em;padding:0 .45em;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-inner);background:var(--color-background-muted);color:var(--color-text-secondary);font:inherit;font-size:.8em;line-height:1.6;vertical-align:.08em}
:root{--voice-bg:var(--color-background-popover);--voice-fg:var(--color-text-primary);--voice-muted:var(--color-text-secondary);--voice-border:var(--color-border);--voice-accent:var(--color-accent);--voice-danger:var(--color-error);--voice-radius:var(--radius-container);--voice-shadow:var(--shadow-med)}
.voice-recovery{display:flex;align-items:center;gap:var(--spacing-2);flex-wrap:wrap}
.live-picker{gap:var(--spacing-1)}.live-picker .row{width:100%}
/* A phone-width row keeps one line for the draft; the panel still has Camera. */
@media(max-width:479px){.composer-camera{display:none}}
.camera-dialog video.camera-preview{display:block;width:100%;max-height:60dvh;aspect-ratio:4/3;object-fit:cover;border-radius:var(--radius-element);background:#000}
.camera-preview[data-facing=user]{transform:scaleX(-1)}
.composer-icon{width:var(--impo-composer-icon-size);height:var(--impo-composer-icon-size)}
.composer-attach-icon{width:calc(var(--impo-composer-icon-size) + var(--impo-line));height:calc(var(--impo-composer-icon-size) + var(--impo-line))}
.composer-agent-button[aria-pressed=true] .personal-agent-avatar{outline:calc(var(--impo-line) * 2) solid var(--color-accent);outline-offset:var(--spacing-1)}
@media(min-width:768px) and (hover:hover) and (pointer:fine){
  .message-actions,.message-actions :is(.copy-button,.reply-action){min-height:var(--impo-message-action-size)}
  .message-actions :is(.copy-button,.reply-action){min-width:var(--impo-message-action-size);width:var(--impo-message-action-size);height:var(--impo-message-action-size);padding:0}
  .message:is(.user,.other) .message-actions,.message.agent .message-time{opacity:0;pointer-events:none}
  .message:is(.user,.other){position:relative}.message.user .message-actions{position:absolute;inset-inline-end:100%;bottom:0;padding-inline-end:var(--spacing-2);white-space:nowrap}
  .message.other .message-actions{position:absolute;inset-inline-start:100%;bottom:0;padding-inline-start:var(--spacing-2);white-space:nowrap}
  .message:hover .message-actions,.message:focus-within .message-actions,.message .message-actions:has([data-copy-state=copied], [data-copy-state=error]){opacity:1;pointer-events:auto}
  .message:hover .message-time,.message:focus-within .message-time{opacity:1;pointer-events:auto}
}
.attachment{font-size:.8rem;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);padding:var(--spacing-1) var(--spacing-2);max-width:100%}.attachment small{min-width:0;max-width:30ch;overflow:hidden;text-overflow:ellipsis}.attachment>.astryx-button{flex-shrink:0}.step{font-size:.8rem;color:var(--color-text-secondary)}.products{overflow-x:auto;padding-bottom:var(--spacing-3);align-items:stretch}.product{width:12rem;min-width:12rem;height:auto;text-align:left;padding:var(--spacing-2);white-space:normal}.product>span{width:100%}.product img{height:11rem;width:100%;object-fit:contain;background:var(--color-background-surface)}.product small,.product strong,.product p{margin-inline:var(--spacing-3)}.product strong{font-size:.9rem;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.product p{margin-top:auto;font-weight:600}.product-placeholder{min-height:9rem;display:grid;place-content:center}.product-detail{flex:1;min-height:0;overflow-y:auto}.product-detail>img{flex-shrink:0;height:20rem;object-fit:contain;align-self:center}.product-description{white-space:pre-wrap}.product-footer{flex-shrink:0;background:var(--color-background-surface);border-top:var(--impo-line) solid var(--color-border)}.product-footer a{color:var(--color-on-accent)}.brief+.brief{padding-top:var(--spacing-3)}.feed-card p{line-height:1.55}.feed-bullets{padding-left:var(--spacing-5);list-style:disc;display:flex;flex-direction:column;gap:var(--spacing-1)}.feed-sources{margin-inline-start:calc(var(--spacing-2) * -1)}.feed-card-actions{margin-inline-start:calc(var(--spacing-2) * -1)}.feed-card-actions .chosen{color:var(--color-accent)}.feed-card-actions .chosen svg{fill:currentColor}.feed-card.lead-card{background:var(--color-accent-muted)}.feed-card h3{font-family:var(--font-family-heading);font-size:var(--impo-section-size);font-weight:var(--font-weight-medium);line-height:1.35}.feed-card ul{padding-left:var(--spacing-5);line-height:1.7}.connection-row{min-height:60px;padding:var(--spacing-3);border-radius:var(--radius-element)}.connection-row:hover{background:var(--color-overlay-hover)}.connection-icon{display:grid;place-items:center;width:32px;height:32px;flex-shrink:0;border-radius:10px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);padding:5px;color:var(--color-icon-secondary)}.connection-icon svg{width:18px;height:18px}.connection-status.connected{color:var(--color-text-accent)}.connection-icon img{width:100%;height:100%;object-fit:contain}.avatar-choice img{display:block;position:absolute;inset:0;width:100%;height:100%;object-fit:cover}.utterance{padding:var(--spacing-4);background:var(--color-background-muted);border-radius:var(--radius-element)}.legal{font-size:12px;line-height:1.5;color:var(--color-text-secondary)}.cl-cardBox{box-shadow:none!important}.cl-card{background:var(--color-background-surface)!important}.fixture-banner{text-align:center;background:var(--impo-peach);font-size:.7rem}.mobile-header,.mobile-dock,.mobile-menu{display:none}.tabs{border-bottom:var(--impo-line) solid var(--color-border);padding-bottom:var(--spacing-3)}

.dialog-body{flex:1 1 auto;min-height:0;overflow-y:auto;overscroll-behavior:contain}
/* Settings: an index of study rows, then one sub-page per hash panel. */
.settings-index[hidden],.settings-panel[hidden]{display:none}
.settings-index{gap:24px}.settings-index>.page-heading{margin-bottom:0}
.settings-page .row{min-height:44px;padding-block:0}
.settings-panel .astryx-switch-field{min-height:var(--impo-control-height)}
.settings-panel>.page-heading{margin-bottom:0}
.settings-panel h3{font-size:19px;font-weight:var(--font-weight-medium);line-height:1.3}
.settings-panel p{line-height:1.55}
.settings-panel .surface{max-width:640px}
.settings-help{font-size:var(--impo-meta-size);line-height:1.5}
.settings-choice-label{font-size:var(--impo-meta-size);font-weight:600;color:var(--color-text-primary)}
.choice-chips .astryx-button{padding-inline:var(--spacing-3);font-size:16px}
.settings-plan-mark{width:44px;height:44px}.settings-plan-mark .impo-mark{width:18px;height:30px}
.settings-confirm{border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-surface)}
.settings-email{overflow-wrap:anywhere}
.confirmation{width:100%;max-width:470px;align-self:center;margin-top:40px;padding:26px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);border-radius:28px;box-shadow:var(--shadow-med)}
.confirmation h1,.confirmation h2{font-size:27px}.confirmation p{line-height:1.7}.confirmation-icon{width:32px;height:32px;color:var(--color-icon-primary)}
/* About you: study memory rows and the compose capsule. */
.memory-row{width:100%;padding:8px 0 20px;border-bottom:var(--impo-line) solid var(--color-border)}
.memory-row .astryx-button svg{width:18px;height:18px}
.about-you-footnote{text-align:center}
/* Sign-in, onboarding and opening: study launch cover, welcome column and system launch. */
.app-opening{min-height:100dvh;background:var(--color-background-body)}
.login-page{min-height:100dvh;background:var(--color-background-body);align-items:stretch}
.launch-cover{position:relative;width:52%;min-height:100dvh;overflow:hidden;flex-shrink:0;background:var(--color-background-body)}
.launch-water{position:absolute;top:0;left:20%;width:90%;height:110%;max-width:none;object-fit:cover;pointer-events:none}
.launch-haze{position:absolute;inset:0;pointer-events:none;background:linear-gradient(to right,var(--color-background-body) 0%,var(--color-background-body) 30%,transparent 70%)}
.launch-identity{position:absolute;top:30%;left:10%;transform:translateY(-50%);display:flex;flex-direction:column;align-items:flex-start;gap:16px;color:var(--color-text-primary);text-decoration:none}
.launch-mark{display:grid;place-items:center;width:108px;height:108px;border-radius:24px;background:light-dark(transparent,#F3F1EC)}.launch-mark .impo-mark{width:47px;height:84px}
.launch-wordmark{font-family:var(--font-family-heading);font-size:76px;line-height:1;font-weight:450;letter-spacing:-.065em}.launch-wordmark:lang(zh){letter-spacing:0}
.launch-slogan{position:absolute;left:10%;bottom:17%}
.launch-slogan p{color:var(--color-text-primary);font-size:40px;line-height:1.24;font-weight:400;letter-spacing:-.035em}
.launch-rule{display:block;width:36px;height:2px;background:#E0914D;margin-top:9px}
.login-or{width:100%;font-size:13px;color:var(--color-text-secondary)}.login-or .rule{flex:1}
.login-form{flex:1;min-width:0;padding:var(--spacing-8) var(--spacing-6);overflow-y:auto}
.welcome{width:100%;max-width:430px;margin-inline:auto;padding-top:15px}
.welcome h1{font-size:39px;letter-spacing:-.045em;line-height:1.13}
.welcome-mark{display:grid;place-items:center;width:64px;height:64px;border-radius:16px;background:#F8F7EF}.welcome-mark .impo-mark{width:24px;height:42px}
.welcome-art{height:170px;background:radial-gradient(ellipse at center,light-dark(#B9C8AC60,#4A614B80),transparent 68%)}.welcome-art img{height:150px;width:auto}.welcome-art img.chosen{width:150px;object-fit:cover;border-radius:28%;border:var(--impo-line) solid var(--impo-edge);box-sizing:border-box}
.onboarding{min-height:100dvh;padding:var(--spacing-8) var(--spacing-6);background:var(--color-background-body)}
@media(max-width:767px){
  .login-page{flex-direction:column}
  .launch-cover{display:none}
  .login-form{padding:var(--spacing-6) var(--spacing-4)}
  .welcome h1{font-size:var(--impo-title-size)}
}
.dialog-body>*{flex-shrink:0}
.astryx-dialog-header{flex-shrink:0}.dialog-footer{flex-shrink:0;border-top:var(--impo-line) solid var(--color-border);background:var(--color-background-surface)}

.composer-tools{min-width:0}.composer-tools>small{min-width:0;overflow-wrap:anywhere}.composer-tools>.astryx-button{flex-shrink:0}
.feed-filter>*{max-width:100%}.brief-masthead time{font-size:var(--impo-caption-size);line-height:1.5}
.moments-post{width:100%;min-width:0;padding-top:var(--spacing-6);border-top:var(--impo-line) solid var(--color-border)}.brief-day+.moments-post{padding-top:0;border-top:0}
.moments-post-header{width:100%;min-width:0}.moments-post-header>.grow{min-width:0}.moments-post-header>.personal-agent-avatar{flex-shrink:0}
.brand-mark.moments-avatar{width:var(--spacing-10);height:var(--spacing-10);border-radius:28%;border:var(--impo-line) solid var(--impo-edge)}.brand-mark.moments-avatar .impo-mark{width:calc(var(--spacing-10) * .4);height:calc(var(--spacing-10) * .66)}
.moments-author{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-message-text-size);line-height:var(--impo-label-leading);font-weight:var(--font-weight-semibold)}
.moments-post-meta{display:flex;align-items:center;gap:var(--spacing-1);min-width:0;overflow:hidden;font-size:var(--impo-meta-size);line-height:var(--impo-label-leading)}.moments-origin{min-width:0;overflow:hidden;text-overflow:ellipsis}.moments-origin-icon{width:var(--spacing-3);height:var(--spacing-3);flex-shrink:0}.moments-post-meta time{flex-shrink:0}
.moments-card{width:100%;min-width:0}.moments-eyebrow{font-size:var(--impo-meta-size);line-height:var(--impo-label-leading);color:var(--color-text-secondary)}
.moments-title{font-family:var(--font-family-body);font-size:var(--impo-message-text-size);line-height:var(--impo-message-leading);font-weight:var(--font-weight-semibold);overflow-wrap:anywhere}.moments-card.is-done .moments-title{color:var(--color-text-secondary)}
.moments-media,.moments-picture{width:100%}
.moments-picture-button{display:flex;align-items:stretch;width:100%;height:auto;min-height:0;padding:0;border:0;border-radius:var(--radius-element);overflow:hidden;background-color:var(--color-background-muted);box-shadow:none}
.moments-picture-button>span>span{display:block;flex:1 1 auto;align-self:stretch;width:100%;min-width:0;overflow:hidden}
.moments-picture-image{display:block;width:100%;height:auto;max-width:none}.moments-picture-button.has-ratio .moments-picture-image{height:100%;object-fit:contain}
.moments-picture-placeholder{width:100%;height:100%;color:var(--color-text-secondary)}
.moments-actions{width:100%}
.moments-card .moments-title,.moments-card>.markdown,.moments-card .feed-bullets{-webkit-user-select:text;user-select:text}.moments-post-header,.moments-eyebrow,.moments-actions{-webkit-user-select:none;user-select:none}
.form-row>*{flex:1 1 var(--impo-field-min-width);min-width:0}
.filter-row>:first-child{flex:1 1 var(--impo-field-min-width);min-width:0}
.schedule-slots{width:100%}
.schedule-slot{width:100%;padding-block:var(--spacing-3);border-bottom:var(--impo-line) solid var(--color-border);justify-content:space-between}
.schedule-slot:last-child{border-bottom:0}
.schedule-slot>.astryx-switch-field{flex:1;min-width:0}
.schedule-slot>.astryx-field{flex-shrink:0}
.support-links>a{display:inline-flex;align-items:center;min-height:var(--impo-control-height)}
.task-row h3,.page h1,.dialog-body p,.connection-row .grow{overflow-wrap:anywhere}
.task-row h3{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.task-row .row-icon,.task-row .row-chevron,.task-row .status{flex-shrink:0}
.conversation-day{margin-top:var(--spacing-2)}.field-caption{font-weight:var(--font-weight-semibold,600)}
.page-heading>*,.filter-row>*{min-width:0}
small,.step,.notice,.suggestions button{font-size:var(--impo-caption-size)}
/* The two original logo shapes breathe independently inside a fixed layout box. */
.impo-mark{display:block;width:0.6em;height:1em;overflow:visible;flex-shrink:0}
.impo-mark-body{fill:var(--impo-logo-body)}
.impo-mark-dot{fill:var(--impo-logo-dot)}
.brand{color:var(--color-text-primary)}.brand .impo-mark{height:var(--spacing-6);width:var(--spacing-6)}
.impo-mark-loading{height:var(--impo-loader-size);width:calc(var(--impo-loader-size) * 0.6)}
.impo-mark-compact{height:var(--impo-loader-compact-size);width:calc(var(--impo-loader-compact-size) * 0.6)}
.impo-mark-loading .impo-mark-dot{animation:impo-dot-float var(--impo-loader-duration) ease-in-out infinite}
.impo-mark-loading .impo-mark-body{animation:impo-body-float var(--impo-loader-duration) ease-in-out infinite}
@keyframes impo-dot-float{0%,100%{transform:translateY(0)}50%{transform:translateY(var(--impo-loader-dot-travel))}}
@keyframes impo-body-float{0%,100%{transform:translateY(0)}50%{transform:translateY(var(--impo-loader-body-travel))}}
@keyframes pulse{50%{opacity:.35;transform:scale(.85)}}
/* Astryx size tokens adapt all controls together; component anatomy stays untouched. */
@media(max-width:767px),(pointer:coarse){[data-astryx-theme=impo]{--size-element-sm:36px;--size-element-md:44px;--size-element-lg:48px}}
@media(max-width:767px){.astryx-app-shell-sidenav{display:none!important}#astryx-app-shell-main{padding-bottom:calc(4.5rem + env(safe-area-inset-bottom));}.mobile-header{display:flex;border-bottom:var(--impo-line) solid var(--color-border);flex-shrink:0}.mobile-header .brand{font-size:var(--impo-brand-size)}.mobile-dock{display:flex;position:fixed;z-index:30;bottom:0;left:0;right:0;padding:var(--spacing-2) var(--spacing-4) calc(var(--spacing-2) + env(safe-area-inset-bottom));background:var(--color-background-surface);border-top:var(--impo-line) solid var(--color-border)}.mobile-dock a{width:3rem;height:3rem;display:grid;place-items:center;border-radius:50%;color:var(--color-icon-secondary)}.mobile-dock a.active{background:var(--color-accent-muted);color:var(--color-accent)}.mobile-menu{display:flex;position:fixed;z-index:29;inset:var(--impo-mobile-header-height) 0 calc(4.5rem + env(safe-area-inset-bottom));background:var(--color-background-surface);overflow:auto}.page{padding:var(--spacing-6) var(--spacing-4) var(--spacing-8)}.page h1{font-size:var(--impo-title-size)}.page-heading{align-items:start}.chat-page{height:auto}.empty{padding:var(--spacing-6) var(--spacing-3)}.empty h2{font-size:var(--impo-title-size)}.suggestions{flex-direction:column}.suggestions button{width:100%}.message.user{max-width:90%}.feed-card{padding:var(--spacing-5)}.feed-card h3{font-size:var(--impo-section-size)}.product-detail>img{height:14rem}.astryx-dialog{max-width:calc(100vw - var(--spacing-4))}}
@media(max-width:767px){
small,.eyebrow,.legal,.notice{font-size:var(--impo-caption-size)}
.filter-row>:first-child{flex-basis:100%}
[data-astryx-theme=impo]{--impo-look-choice-size:calc(var(--spacing-6) * 2)}

}
@media(max-width:767px){
  .chat-page[data-conversation=main]>.top-bar{display:none}
  .mobile-agent-name{display:flex;align-items:center;gap:var(--spacing-3);min-width:0;text-decoration:none;color:var(--color-text-primary)}
  .mobile-agent-name b{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-message-text-size);font-weight:var(--font-weight-semibold)}
  .mobile-header .owner-switch-name{font-size:var(--impo-message-text-size);font-weight:var(--font-weight-semibold)}
  .chat-composer-dock{padding:var(--spacing-2) var(--spacing-4) var(--spacing-3)}
}
@media(max-width:359px){.avatar-options{display:grid;grid-template-columns:repeat(3,calc(var(--spacing-6) * 2))}.page-heading h1{font-size:var(--impo-title-size)}}
@media(prefers-reduced-motion:reduce){*,*::before,*::after{animation:none!important;scroll-behavior:auto!important;transition:none!important}}
@media print{.sidebar,.mobile-header,.mobile-dock,.no-print,.page-heading button,.fixture-banner{display:none!important}.astryx-app-shell,#astryx-app-shell-main{height:auto!important;overflow:visible!important}#astryx-app-shell-main{display:flex;flex-direction:column}.fixture-banner{flex-shrink:0}.page{flex-shrink:0;max-width:none;padding:0}.feed-card{break-inside:avoid}.brief{break-after:page}body{background:white}}
.note-list{margin:0;padding-left:21px;list-style:disc;display:flex;flex-direction:column;gap:var(--spacing-2)}.note-list ul{list-style:circle}.note-list ul{margin:var(--spacing-1) 0 0;padding-left:var(--impo-prose-list-indent,26px);display:flex;flex-direction:column;gap:var(--spacing-1)}.note-list li{line-height:var(--line-height-relaxed)}.note-list li::marker{color:var(--color-text-secondary)}.note-highlights{padding:16px;background:var(--color-background-muted);border-radius:14px}.note-highlights .note-list{padding-left:18px}.note-highlights .note-list{gap:var(--spacing-2)}.note-cites{display:inline;white-space:nowrap;margin-left:.15em}.note-cite{display:inline-flex;align-items:center;justify-content:center;min-width:28px;height:28px;padding:0 6px;margin:-6px 0;border:0;border-radius:8px;background:transparent;color:var(--color-accent);font:inherit;font-size:11px;line-height:1;vertical-align:middle;cursor:pointer}.note-cite:hover,.note-cite[aria-expanded=true]{background:var(--color-accent-muted)}.note-cite:focus-visible{outline:2px solid var(--color-accent);outline-offset:1px}.note-source{margin:var(--spacing-3) 0 var(--spacing-1)}.note-cite-ring{display:inline-flex;align-items:center;justify-content:center;box-sizing:border-box;min-width:16px;height:16px;padding:0 3px;border:1px solid currentColor;border-radius:8px;font-size:10px;font-weight:600;line-height:1;font-variant-numeric:tabular-nums}.note-source-number{min-width:24px;height:24px;padding:0 6px;border-radius:12px;font-size:13px;color:var(--color-accent)}.note-source-text{white-space:pre-wrap;line-height:1.65}
/* Chapters: a tinted heading chip and a rail in the chapter's tone down the left of its bullets. Five tones cycle. */
.note-chapter{--tone:var(--color-text-secondary);--tone-tint:var(--color-background-surface);display:flex;flex-direction:column;gap:var(--spacing-3)}
.note-chapter[data-tone="0"]{--tone:light-dark(#1E7A4C,#7CD3A4);--tone-tint:light-dark(#1E7A4C1F,#7CD3A429)}
.note-chapter[data-tone="1"]{--tone:light-dark(#B23A8A,#F08AD0);--tone-tint:light-dark(#B23A8A1F,#F08AD029)}
.note-chapter[data-tone="2"]{--tone:light-dark(#B9601A,#F2A867);--tone-tint:light-dark(#B9601A1F,#F2A86729)}
.note-chapter[data-tone="3"]{--tone:light-dark(#1F63B8,#7FB4F5);--tone-tint:light-dark(#1F63B81F,#7FB4F529)}
.note-chapter[data-tone="4"]{--tone:light-dark(#6A47B8,#B59CF0);--tone-tint:light-dark(#6A47B81F,#B59CF029)}
.chapter-chip{max-width:76%;padding:6px 10px;border-radius:8px;background:var(--tone-tint);color:var(--tone);font-size:16px;line-height:1.35;letter-spacing:-.015em}
.note-chapter .timestamp{font-size:10px;white-space:nowrap}
.chapter-body{margin-left:12px;padding-left:16px;border-left:2px solid var(--tone)}
.chapter-body .note-list>li{font-size:15px;line-height:1.65}.chapter-body .note-list>li::marker{color:var(--tone)}
/* Tables: a bordered grid that scrolls sideways on narrow screens; the first column names the row. */
.note-table-wrap{max-width:100%;overflow-x:auto;-webkit-overflow-scrolling:touch;border:1px solid var(--color-border);border-radius:var(--radius-element)}
.note-table-caption{padding:var(--spacing-3) var(--spacing-4) 0;font-weight:var(--font-weight-medium)}
.note-table{width:100%;min-width:28rem;border-collapse:collapse;font-size:.95rem;line-height:1.5}
.note-table th,.note-table td{padding:var(--spacing-2) var(--spacing-4);border-top:1px solid var(--color-border);text-align:left;vertical-align:top}
.note-table thead th{border-top:0;background:var(--color-background-surface);color:var(--color-text-secondary);font-weight:var(--font-weight-medium);font-size:.85rem;white-space:nowrap}
.note-table tbody th{font-weight:var(--font-weight-medium);min-width:9rem}
.note-table td{min-width:7rem}
.note-table tbody tr:nth-child(even){background:var(--color-background-muted)}
.muted{color:var(--color-text-secondary)}
.section-label{font-weight:var(--font-weight-medium);color:var(--color-text-secondary)}
/* Rewind reading: speaker chips and inline badges, numbered timestamps and the Transcript reader. */
.speaker-chip{min-height:44px;padding:6px 10px;border:0;border-radius:6px;background:var(--color-background-muted);color:var(--color-text-primary);font:inherit;font-size:13px;line-height:1.35;text-align:left;cursor:pointer;transition:background-color var(--duration-fast) var(--ease-standard)}.speaker-chip:hover{background:var(--color-overlay-hover)}
.speaker-badge{display:inline;padding:3px 7px;border-radius:6px;background:var(--color-background-muted);color:var(--color-text-primary);font-size:.85em;font-weight:400;white-space:nowrap;box-decoration-break:clone;-webkit-box-decoration-break:clone}
.timestamp{min-width:36px;font-size:11px;font-variant-numeric:tabular-nums;color:var(--color-text-secondary)}
.transcript-passage{padding:0 0 15px;user-select:text}.transcript-passage .speaker-badge{font-size:13px}.transcript-passage .timestamp{font-size:12px}.transcript-passage>p{font-size:16px;line-height:1.65;white-space:pre-wrap}
.note-hint{font-size:var(--impo-meta-size);line-height:1.5;color:var(--color-text-secondary)}
.note-document{max-width:680px;width:100%}.note-paragraph{font-size:16px;line-height:1.7;white-space:pre-wrap}.note-document .note-list>li{line-height:1.7}.note-section-heading{font-size:19px;line-height:1.3;letter-spacing:-.015em}
.speaker-sample{flex:1;margin:0;line-height:1.55}
.speaker-question-text{flex:1;min-width:12rem;margin:0;color:var(--color-text-secondary)}
.note-composer-dock{position:sticky;bottom:0;z-index:2;flex-shrink:0;margin-top:auto;width:100%;max-width:750px;align-self:center;padding:10px 32px 24px;background:var(--color-background-body)}
.note-composer{padding:10px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border-emphasized);border-radius:var(--impo-composer-radius)}.note-composer>:first-child{flex:1;min-width:0}
/* Rewind library: day eyebrows above book rows; the summary stays a muted second line. */
.rewind-library .eyebrow{padding-top:var(--spacing-3)}.rewind-day{gap:0}.rewind-row-summary{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.desktop-rewind{width:100%}.rewind-choices-label{font-size:var(--impo-meta-size);font-weight:600}
#astryx-app-shell-main{scroll-padding-top:var(--impo-toolbar-height)}
.rewind-overlay{position:fixed;inset:var(--spacing-3);z-index:52;pointer-events:none}
.rewind-window{position:absolute;top:min(var(--impo-toolbar-height),20%);right:0;max-inline-size:100%;pointer-events:auto;background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);box-shadow:var(--shadow-med)}
.rewind-clock{font-size:var(--impo-meta-size);color:var(--color-text-secondary);font-variant-numeric:tabular-nums}
.pixel-wave{width:var(--spacing-12);min-width:0;height:var(--spacing-7);color:var(--color-text-secondary)}
/* Rewind confirmation: only the final action carries solid destructive colour. */
.rewind-confirm{--color-error-muted:light-dark(#A13D32,#F4ABA0);--color-error:light-dark(#FFF8F6,#371A16);padding:26px;border-radius:28px;box-shadow:var(--shadow-med)}.rewind-confirm h3{font-size:23px;line-height:1.22}.rewind-confirm-icon{width:32px;height:32px;color:var(--color-icon-primary)}
.rewind-voice{padding:var(--spacing-4) var(--spacing-5)}.rewind-voice p{line-height:1.55}
@media(max-width:767px){.note-composer-dock{padding:var(--spacing-2) var(--spacing-4) var(--spacing-3)}}
.phone-field{display:flex;flex-direction:column;gap:var(--spacing-1);width:100%}.phone-field-label{font-size:15px;font-weight:500;line-height:24px;color:var(--color-text-secondary)}
.phone-field-row{display:flex;align-items:stretch;height:44px;border:1px solid var(--color-border-emphasized);border-radius:12px;background:var(--color-background-surface);overflow:hidden;transition:box-shadow .15s}.phone-field-row:hover{box-shadow:var(--shadow-inset-hover)}.phone-field-row:focus-within{border-color:var(--color-accent);box-shadow:0 0 0 1px var(--color-accent)}
.phone-field-country{display:flex;align-items:center;gap:6px;padding:0 10px 0 12px;border:0;border-right:1px solid var(--color-border-emphasized);background:transparent;color:var(--color-text-primary);font:inherit;font-variant-numeric:tabular-nums;white-space:nowrap;cursor:pointer}.phone-field-country:hover{background:var(--color-overlay-hover)}.phone-field-country:focus-visible{outline:none;background:var(--color-overlay-hover)}.phone-field-country svg{color:var(--color-text-secondary)}
.phone-field-flag{font-size:20px;line-height:1}.phone-field-number{flex:1;min-width:0;padding:0 12px;border:0;outline:none;background:transparent;color:var(--color-text-primary);font:inherit;font-size:16px;font-variant-numeric:tabular-nums}.phone-field-number::placeholder,.code-field::placeholder{color:var(--color-text-secondary);opacity:.6}
.profile-links{width:100%}.profile-link-row{display:flex;align-items:center;gap:12px;height:44px;padding:0 12px;border:1px solid var(--color-border-emphasized);border-radius:12px;background:var(--color-background-surface);color:var(--color-text-primary);transition:box-shadow .15s}.profile-link-row:hover{box-shadow:var(--shadow-inset-hover)}.profile-link-row:focus-within{border-color:var(--color-accent);box-shadow:0 0 0 1px var(--color-accent)}.profile-link-row svg{flex:none;color:var(--color-text-secondary)}.profile-link-row span{flex:none;width:84px;font-weight:500}.profile-link-row input{flex:1;min-width:0;height:100%;border:0;outline:none;background:transparent;color:inherit;font:inherit;font-size:16px}.profile-link-row input::placeholder{color:var(--color-text-secondary);opacity:.6}
.code-field{height:56px;width:100%;padding:0 12px;border:1px solid var(--color-border-emphasized);border-radius:12px;background:var(--color-background-surface);color:var(--color-text-primary);font:inherit;font-size:26px;font-weight:500;letter-spacing:.45em;text-indent:.45em;text-align:center;font-variant-numeric:tabular-nums;outline:none}.code-field:focus{border-color:var(--color-accent);box-shadow:0 0 0 1px var(--color-accent)}
.country-list{display:flex;flex-direction:column;max-height:min(380px,60dvh)}.country-search{display:flex;align-items:center;gap:var(--spacing-2);padding:12px 14px;border-bottom:1px solid var(--color-border);color:var(--color-text-secondary)}.country-search input{flex:1;min-width:0;border:0;outline:none;background:transparent;color:var(--color-text-primary);font:inherit}
.country-rows{list-style:none;margin:0;padding:6px;overflow-y:auto}.country-row{display:grid;grid-template-columns:24px 1fr auto 16px;align-items:center;gap:10px;width:100%;padding:8px 10px;border:0;border-radius:var(--radius-element);background:transparent;color:var(--color-text-primary);font:inherit;text-align:left;cursor:pointer}.country-row:hover,.country-row:focus-visible{outline:none;background:var(--color-overlay-hover)}.country-row[aria-current=true]{font-weight:600}
.country-row-name{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.country-row-dial{color:var(--color-text-secondary);font-variant-numeric:tabular-nums}.country-row-check{display:flex;color:var(--color-accent)}.country-divider{height:1px;margin:6px 10px;background:var(--color-border)}.country-empty{padding:16px;text-align:center;color:var(--color-text-secondary)}

.echo-transcript{max-width:680px}.transcript-passage>.speaker-badge{align-self:flex-start;width:fit-content}.transcript-passage{content-visibility:auto;contain-intrinsic-size:auto 120px}.rewind-usage{font-size:12px;line-height:1.6;color:var(--color-text-secondary)}
/* Family (contracts/family.md, contracts/family-everyday.md): the switch in Main Chat's top bar, faces, the open
   Family's heading and name line, and the Family page. Controls are Astryx; these lay out content. */
:root{--impo-unread-red:light-dark(#FF3B30,#FF453A)}
.family-mark{flex-shrink:0;color:var(--color-accent)}
.family-notice{margin:var(--spacing-3) var(--spacing-4) 0}
/* The switch (The switch's layout): one row of picture, 8 px, name, 4 px, chevron, in the room between the bar's
   buttons; FamilyContext moves it onto the bar's centre when it fits. The button's own 8 px padding is the
   clearance to the buttons beside it. Only the name gives way. */
.switch-region{flex:1 1 0;min-width:0;align-self:stretch;display:flex;align-items:center;justify-content:center}
.owner-switch.owner-switch{position:relative;height:auto;min-height:44px;min-width:0;max-width:100%;padding:0 var(--spacing-2);pointer-events:auto}
.owner-switch-row{display:flex;align-items:center;min-width:0;max-width:100%}
.owner-switch-picture{position:relative;display:inline-flex;flex-shrink:0}
.owner-switch-name{min-width:0;margin-inline-start:8px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--color-text-primary);font-family:var(--font-family-body);font-size:15px;line-height:1.4;font-weight:550;letter-spacing:0}
.owner-switch.owner-switch .owner-switch-chevron{flex-shrink:0;width:12px;height:12px;margin-inline-start:4px;color:var(--color-text-secondary)}
.owner-switch.owner-switch .owner-switch-picture+.owner-switch-chevron{margin-inline-start:8px}
.switch-unit{position:relative;display:flex;align-items:center;gap:8px;min-width:0;max-width:100%}
.switch-unit>.switch-settings{flex-shrink:0}
.switch-start .switch-unit>.switch-settings{margin-inline-end:8px}
.space-picture{display:inline-flex;align-items:center;justify-content:center;flex-shrink:0}
.space-picture-empty{border-radius:50%}
.space-picture .personal-agent-avatar{width:28px;height:28px}
/* Unread marks (contracts/read-state.md, Unread marks), all red: a count is always unread chat (a menu row, a session
   row, Main Chat), a dot is always new Today posts. Neither moves anything; the switch itself carries none. */
.space-count,.session-count,.unread-count{display:inline-grid;place-items:center;flex-shrink:0;min-width:18px;height:18px;padding:0 5px;border-radius:9px;background:var(--impo-unread-red);color:#fff;font-size:11px;font-weight:600;line-height:1;font-variant-numeric:tabular-nums;vertical-align:middle}
.space-dot,.unread-dot{display:inline-block;flex-shrink:0;width:8px;height:8px;border-radius:50%;background:var(--impo-unread-red);vertical-align:middle}
.row-title .session-count,.gadget-card h2 .session-count{margin-inline-start:var(--spacing-2)}
.button-mark,.dock-mark{position:relative;display:inline-flex;flex-shrink:0}
.button-mark>.sidebar-item-count{top:2px;right:0;pointer-events:none;box-shadow:0 0 0 2px var(--color-background-body)}
.sidebar-heading .button-mark>.sidebar-item-count{top:-6px;right:-6px;box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}
.mobile-header .button-mark>.sidebar-item-count{box-shadow:0 0 0 2px var(--color-background-surface)}
.dock-mark>.sidebar-item-count,.dock-mark>.sidebar-item-dot{pointer-events:none;box-shadow:none}
.sidebar-heading-end{display:flex;align-items:center;gap:4px;flex-shrink:0}
.sidebar-heading[data-collapsed] .sidebar-heading-end{flex-direction:column}
.other-spaces-region{display:flex;align-items:center;flex-shrink:0}
.other-spaces.other-spaces{height:28px;min-height:28px;padding:0 6px}
.other-spaces-row{display:inline-flex;align-items:center;gap:6px}
.other-spaces-label{font-size:12px;color:var(--color-text-secondary);white-space:nowrap}
.mobile-menu>.other-spaces-region{align-self:flex-start}
/* The switch's menu: at most 320 px and the screen less 32 px; a long space name ends with "…" so its count and
   check mark always show. */
.owner-switch-menu.owner-switch-menu{max-inline-size:min(320px,calc(100vw - 32px))}
/* The same switch at the leading edge of the sidebar's header and of the phone header outside Main Chat: the name gives
   way before the collapse button. The heading keeps its 44 px (32 + 12 below), so the rows under it never move. On the
   sidebar's shade the faces are ringed in that shade. Folded to icons it is the picture. */
.switch-start{flex:1 1 0;min-width:0;display:flex;align-items:center;justify-content:flex-start}
.sidebar-heading[data-switch]{height:44px;margin-bottom:0}
.sidebar-heading[data-switch][data-collapsed]{height:auto;margin-bottom:12px}
.sidebar-heading[data-collapsed] .switch-start{flex:none;justify-content:center}
.sidebar-heading[data-collapsed] .owner-switch.owner-switch{padding:0 4px}
.sidebar-heading .face-pile>.person-face{box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}
.space-row-name{display:block;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.person-face{position:relative;display:inline-grid;place-items:center;flex:0 0 auto;border-radius:50%;overflow:hidden;background:var(--color-accent-muted);color:var(--color-text-primary);font-weight:600;line-height:1}
.person-face img{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;opacity:0}
.person-face img[data-shown]{opacity:1}
.face-pile{display:inline-flex;flex:0 0 auto}
.face-pile>.person-face{box-shadow:0 0 0 2px var(--color-background-body)}
.face-pile>*+*{margin-inline-start:calc(var(--face,28px) * var(--face-overlap,.3) * -1)}
.family-heading{display:flex;align-items:center;gap:var(--spacing-2);min-width:0;color:var(--color-text-primary)}
.family-heading-mark{display:inline-grid;place-items:center}
.family-heading-name{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.top-bar-heading{min-width:0;line-height:1.15}
.top-bar-title .top-bar-space{color:var(--color-text-secondary);font-size:12px}
.family-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:var(--spacing-3)}
.family-member{min-height:44px}
.family-invite{display:flex;flex-direction:column;max-width:640px;gap:var(--spacing-4);border-radius:28px;padding:19px}
.family-join small{color:var(--color-text-secondary)}
.family-join [data-testid=join-paste]{flex-shrink:0}
.family-error{color:var(--color-text-red)}
.family-attention{color:var(--color-text-orange)}
.family-change-icon{display:inline-flex;flex:0 0 auto;color:var(--color-icon-accent)}
.invite-code-card{max-width:560px}
.invite-code{margin:0;font-family:var(--font-family-code);font-size:28px;line-height:1.2;letter-spacing:.06em;user-select:all}
.family-quiet-actions{align-items:flex-start;padding-top:var(--spacing-5)}
.model-maker{width:var(--spacing-6);height:var(--spacing-6);flex-shrink:0;background:currentColor;mask-size:contain;mask-position:center;mask-repeat:no-repeat}
.model-maker-dot{width:var(--spacing-2);height:var(--spacing-2);margin:var(--spacing-2);border-radius:var(--radius-full);background:var(--color-icon-secondary)}
.memory-panel[hidden]{display:none}
.settings-layout{flex:1;min-height:0;width:100%;padding:var(--spacing-6);overflow:hidden}
.settings-layout>.settings-index{width:var(--impo-settings-nav-width);flex-shrink:0;min-width:0;height:100%;overflow-y:auto;padding-bottom:var(--spacing-6)}
.settings-layout>.settings-detail{flex:1;min-width:0;height:100%;overflow-y:auto;padding:0 var(--spacing-2) var(--spacing-6)}
.settings-layout .settings-list-group{padding:var(--spacing-1)}
.settings-layout .settings-row,.settings-account-card{white-space:normal;text-align:start;min-width:0}
.settings-internal-group:has(>.settings-list-group:empty){display:none}
.settings-row[aria-current=page],.settings-account-card[aria-current=page]{background:var(--color-accent-muted)}
.settings-account-card .grow{overflow-wrap:anywhere}
.settings-account-card .settings-account-name{flex:0 1 auto;min-width:0}
.settings-account-card .settings-account-plan{flex:none}
.settings-layout .settings-panel{width:100%;max-width:var(--impo-settings-width);padding:var(--spacing-2)}
.settings-layout .settings-index[hidden],.settings-layout .settings-detail[hidden]{display:none}
@media(max-width:959px){.settings-layout{display:block;overflow:visible;flex:none;padding:var(--spacing-6) var(--spacing-4)}.settings-layout>.settings-index,.settings-layout>.settings-detail{width:100%;height:auto;overflow:visible;max-width:var(--impo-settings-width);margin-inline:auto;padding:0}.settings-layout .settings-panel{padding:0}}
/* One window-aligned bitmap: bars and their fades sample the same viewport coordinates. */
.impo-shell.impo-shell,.impo-shell #astryx-app-shell-main,.onboarding,.login-page,.launch-cover,.app-opening,.shared-reply{background-color:var(--color-background-body);background-image:var(--impo-frosted-background);background-size:cover;background-position:center;background-attachment:fixed}
.top-bar,.mobile-header,.chat-composer-dock,.note-composer-dock{background-color:transparent;background-image:var(--impo-frosted-background);background-size:cover;background-position:center;background-attachment:fixed;border-bottom:0}
.top-bar::after,.mobile-header::after,.chat-composer-dock::before,.note-composer-dock::before{content:"";position:absolute;inset-inline:0;height:var(--impo-edge-fade);pointer-events:none;background-image:var(--impo-frosted-background);background-size:cover;background-position:center;background-attachment:fixed}
.top-bar::after,.mobile-header::after{top:100%;mask-image:linear-gradient(black,transparent)}
.chat-page .top-bar::after{height:var(--impo-chat-fade)}
.chat-composer-dock{position:relative;z-index:2}
.chat-composer-dock::before,.note-composer-dock::before{bottom:100%;mask-image:linear-gradient(transparent,black)}
.composer-region{background:transparent}
.surface,.feed-card.lead-card,.gadget-card,.rewind-day,.settings-list-group,.settings-group,.rewind-browser-notice{background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge);box-shadow:var(--shadow-low);border-radius:var(--radius-container)}
.gadget-list>li:not(.gadget-card){padding:var(--spacing-2);background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-container);box-shadow:var(--shadow-low)}
.gadget-list>li>.row{width:100%}
.settings-list-group{padding:var(--spacing-2)}
.settings-list-group>.row{align-self:stretch;padding:var(--spacing-4);min-height:var(--impo-control-height)}
.settings-group,.rewind-day{padding:var(--spacing-4)}
.rewind-day>.row{width:100%}
.message.agent{margin-inline-end:var(--impo-reply-inset);padding:var(--spacing-4);padding-bottom:var(--spacing-1);background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-container);box-shadow:var(--shadow-low)}
.message.agent>.message-main{gap:var(--spacing-3)}
/* Before a reply has words or files its body is empty: drop it so the gap above the activity line goes too, and pad the line's bottom to match the bubble's top. */
.message.agent .message-body:not(:has(>:not(.message-parts:empty))){display:none}
.message.agent>.message-main>.message-status:last-child{padding-block-end:calc(var(--spacing-4) - var(--spacing-1))}
.message-day time{padding:var(--spacing-1) var(--spacing-3);border-radius:var(--radius-full);background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge)}
.mobile-agent-name,.top-bar-title[data-agent],.mobile-header .owner-switch,.top-bar .owner-switch{background:var(--impo-glass);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-full);box-shadow:var(--shadow-med);backdrop-filter:var(--impo-glass-blur)}
.top-bar-title[data-agent]{inset-inline:auto;left:50%;transform:translateX(-50%);top:var(--spacing-2);bottom:var(--spacing-2);max-width:50%;padding-inline:var(--spacing-4)}
.greeting-orb{width:calc(var(--spacing-10) * 3);height:calc(var(--spacing-10) * 3);object-fit:contain;align-self:flex-start}
.composer-quote{min-width:0;margin:var(--spacing-1);padding-inline-start:var(--spacing-3);border-inline-start:var(--spacing-1) solid var(--color-accent)}
.composer-quote-preview{min-width:0;overflow:hidden;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;font-size:var(--impo-caption-size);color:var(--color-text-secondary)}
.composer-quote-preview .markdown,.composer-quote-preview p{font-size:inherit;line-height:var(--impo-label-leading);margin:0}
.composer-quote-preview p{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.mobile-dock-backdrop{display:none}
@media(max-width:767px){
  #astryx-app-shell-main{padding-bottom:calc(var(--impo-dock-height) + var(--spacing-4) + env(safe-area-inset-bottom))}
  .mobile-header{position:relative;z-index:4}
  .mobile-agent-name{gap:var(--spacing-2);padding:var(--spacing-1) var(--spacing-3)}
  .mobile-header-trailing{gap:var(--spacing-2)}
  .mobile-dock{bottom:calc(var(--spacing-3) + env(safe-area-inset-bottom));inset-inline:var(--spacing-3);padding:var(--spacing-1);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-full);background:var(--impo-glass);box-shadow:var(--shadow-med);backdrop-filter:var(--impo-glass-blur);gap:var(--spacing-1)}
  .mobile-dock a{display:flex;flex-direction:column;justify-content:center;gap:var(--spacing-1);flex:1;width:auto;min-width:0;height:calc(var(--impo-dock-height) - var(--spacing-4));border-radius:var(--radius-full);text-decoration:none}
  .mobile-dock>button{flex-shrink:0;align-self:center}
  .mobile-dock a small{font-size:var(--impo-meta-size);line-height:var(--impo-label-leading);white-space:nowrap;color:inherit}
  .mobile-dock-backdrop{display:block;position:fixed;z-index:29;pointer-events:none;inset:auto 0 0;height:calc(var(--impo-dock-height) + var(--spacing-10) + env(safe-area-inset-bottom));background-image:var(--impo-frosted-background);background-size:cover;background-position:center;background-attachment:fixed;mask-image:linear-gradient(transparent,black var(--impo-edge-fade))}
  .mobile-menu{z-index:31}
}
@media(prefers-reduced-transparency:reduce){
  [data-astryx-theme]{--color-background-card:var(--color-background-surface);--impo-glass:var(--color-background-surface);--impo-glass-blur:none}
}
`;
