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
.sidebar{position:relative;display:flex;flex-direction:column;width:100%;height:100%;min-height:0;overflow:hidden;--focus-outline-offset:calc(-1 * var(--focus-outline-width));--impo-sidebar-float:44px;--impo-sidebar-inset:calc(var(--impo-sidebar-float) + var(--spacing-8))}
.sidebar-heading{display:flex;align-items:center;justify-content:space-between;gap:var(--spacing-2);flex-shrink:0;min-height:44px}.sidebar-heading .brand{padding-inline:var(--spacing-2);font-size:19px}.sidebar-heading[data-collapsed]{flex-direction:column;gap:4px;justify-content:center;margin-bottom:var(--spacing-2)}.sidebar-heading[data-collapsed] .brand{padding:0;justify-content:center}
.brand{display:flex;align-items:center;gap:var(--spacing-2);font-family:var(--font-family-heading);font-size:var(--impo-brand-size);font-weight:var(--font-weight-medium);letter-spacing:0;text-decoration:none;line-height:var(--spacing-6)}
.brand-mark{display:grid;place-items:center;width:30px;height:30px;flex-shrink:0;border-radius:25%;background:#F8F7EF}.brand .brand-mark .impo-mark{width:14px;height:22px}
.rewind-mark{display:block;flex-shrink:0;object-fit:contain}.astryx-button img.rewind-mark{width:28px;height:28px;max-width:none}
.navigation-icon{width:var(--impo-nav-icon-size);height:var(--impo-nav-icon-size);color:var(--impo-navigation-icon,var(--color-icon-secondary))}
.impo-shell.impo-shell{background:light-dark(#EAE7E0,#121614)}.impo-shell .astryx-app-shell-sidenav{background:var(--impo-sidebar);box-shadow:none;padding:12px 8px;transition:width .2s ease}.sidebar-scroll{flex:1 1 0;min-height:0;overflow-x:hidden;overflow-y:auto;overscroll-behavior:contain;padding-bottom:var(--impo-sidebar-inset);-webkit-mask-image:linear-gradient(#000 calc(100% - var(--impo-sidebar-inset)),transparent calc(100% - var(--spacing-3)));mask-image:linear-gradient(#000 calc(100% - var(--impo-sidebar-inset)),transparent calc(100% - var(--spacing-3)))}.sidebar-pages{display:flex;flex-direction:column;gap:2px;flex-shrink:0;padding-top:var(--spacing-2)}.sidebar-page-line{display:flex;align-items:center;gap:var(--spacing-2);min-width:0}.sidebar-page-line>.sidebar-row{flex:1 1 0;width:auto;min-width:0}.sidebar-page-line>.astryx-button:not(.sidebar-row){flex-shrink:0;min-width:0;min-height:calc(var(--impo-sidebar-float) - var(--spacing-2));margin-inline-end:var(--spacing-2)}.sidebar-page-inner{display:flex;align-items:center;gap:var(--spacing-4);width:100%;min-width:0}.sidebar-page-icon{display:inline-grid;place-items:center;flex-shrink:0;width:var(--impo-sidebar-page-frame,var(--impo-sidebar-page-icon));height:var(--impo-sidebar-page-icon);color:var(--color-icon-primary)}.sidebar-page-icon svg{width:var(--impo-sidebar-page-icon);height:var(--impo-sidebar-page-icon)}.sidebar-page-text{display:flex;flex-direction:column;flex:1 1 auto;min-width:0}.sidebar-page-title,.sidebar-page-hint{overflow-wrap:anywhere;hyphens:auto}.sidebar-page-hint{font-size:var(--impo-meta-size);line-height:1.35;font-weight:var(--font-weight-normal);letter-spacing:0;color:var(--color-text-secondary)}.sidebar-page-end{display:inline-flex;align-items:center;gap:var(--spacing-2);flex-shrink:0;margin-inline-start:auto}.sidebar-page-chevron{width:18px;height:18px;color:var(--color-icon-secondary)}.sidebar-more-list{--impo-sidebar-page-height:44px;--impo-sidebar-page-size:var(--impo-nav-text-size);--impo-sidebar-page-icon:20px}.sidebar-more-list .sidebar-page-inner{gap:var(--spacing-3)}.sidebar-more-heading{flex-shrink:0;min-height:44px}.sidebar-more-title{margin:0;font-size:var(--impo-nav-text-size);font-weight:var(--font-weight-semibold);line-height:var(--impo-label-leading)}.sidebar-search{flex-shrink:0;min-height:44px;padding-inline:var(--spacing-1)}.sidebar-search>:first-child{flex:1 1 auto;min-width:0}.sidebar-icons{display:flex;flex-direction:column;align-items:center;gap:var(--spacing-1);padding-top:var(--spacing-1)}.sidebar-icons .button-mark>.sidebar-item-dot{top:6px;right:6px}.sidebar-icons .button-mark>.sidebar-item-count{top:0;right:-2px}.sidebar[data-collapsed]{align-items:center;--impo-control-height:38px}.sidebar[data-collapsed] .sidebar-scroll{width:100%;padding-bottom:0;-webkit-mask-image:none;mask-image:none}.sidebar-bottom{position:absolute;inset:auto 0 0;display:flex;flex-direction:column;gap:var(--spacing-2);padding:var(--spacing-2) var(--spacing-1) 0;pointer-events:none}.sidebar-bottom[data-collapsed]{position:static;flex-shrink:0;align-items:center;gap:var(--spacing-1);padding:var(--spacing-2) 0 0;pointer-events:auto}.sidebar-bottom-row{display:flex;align-items:center;justify-content:space-between;gap:var(--spacing-2)}.sidebar-update,.sidebar-new,.sidebar-capsule{pointer-events:auto}.sidebar-update:empty{display:none}.sidebar-update .astryx-button{width:100%}.sidebar:has(.sidebar-update:not(:empty)){--impo-sidebar-inset:calc(var(--impo-sidebar-float) + var(--impo-control-height) + var(--spacing-10))}.sidebar-new.sidebar-new{min-height:var(--impo-sidebar-float);padding-inline:var(--spacing-4) var(--spacing-5);font-size:var(--impo-nav-text-size);box-shadow:var(--shadow-med)}.sidebar-capsule{box-sizing:border-box;min-height:var(--impo-sidebar-float);padding:var(--spacing-1);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-full);background:var(--impo-glass);box-shadow:var(--shadow-med);-webkit-backdrop-filter:var(--impo-glass-blur);backdrop-filter:var(--impo-glass-blur);--impo-control-height:calc(var(--impo-sidebar-float) - var(--spacing-2) - 2px)}.sidebar-overlay{position:fixed;inset:0;width:100vw;height:100dvh;max-width:none;max-height:none;margin:0;padding:0;border:0;overflow:hidden;color:var(--color-text-primary);background:var(--impo-sidebar-frost);-webkit-backdrop-filter:var(--impo-sidebar-blur);backdrop-filter:var(--impo-sidebar-blur);touch-action:pan-y;transition:transform .18s ease-out,opacity .18s ease-out;--impo-sidebar-page-height:56px;--impo-sidebar-page-size:24px;--impo-sidebar-page-icon:24px;--impo-sidebar-page-frame:30px;--impo-sidebar-task-height:44px;--impo-sidebar-task-size:var(--impo-message-text-size)}.sidebar-overlay[open]{display:flex;animation:sidebar-overlay-in .24s cubic-bezier(.2,.8,.2,1)}.sidebar-overlay::backdrop{background:transparent}.sidebar-overlay[data-dragging]{transform:translateX(var(--sidebar-drag,0px));transition:none;animation:none}.sidebar-overlay[data-closing]{transform:translateX(-100%);opacity:0;animation:none}@keyframes sidebar-overlay-in{from{transform:translateX(-32px);opacity:0}}.sidebar-overlay>.sidebar{box-sizing:border-box;width:min(100%,440px);padding:max(var(--spacing-3),env(safe-area-inset-top)) max(var(--spacing-3),env(safe-area-inset-right)) 0 max(var(--spacing-3),env(safe-area-inset-left));--impo-sidebar-float:52px;--impo-sidebar-inset:calc(var(--impo-sidebar-float) + var(--spacing-10) + env(safe-area-inset-bottom))}.sidebar-overlay .sidebar-bottom{padding:var(--spacing-3) max(var(--spacing-4),env(safe-area-inset-right)) max(var(--spacing-4),env(safe-area-inset-bottom)) max(var(--spacing-4),env(safe-area-inset-left))}.sidebar-overlay .sidebar-more-list{--impo-sidebar-page-height:52px;--impo-sidebar-page-size:19px;--impo-sidebar-page-icon:22px;--impo-sidebar-page-frame:22px}.sidebar-overlay .sidebar-scroll{touch-action:pan-y}.impo-shell .sidebar{--impo-sidebar-page-height:48px;--impo-sidebar-page-size:20px;--impo-sidebar-page-icon:22px}.sidebar-overlay .sidebar-more-title{font-size:var(--font-size-lg)}.sidebar-close.sidebar-close{position:absolute;top:max(var(--spacing-3),env(safe-area-inset-top));inset-inline-end:max(var(--spacing-3),env(safe-area-inset-right))}.sidebar-close:not(:focus-visible){opacity:0;pointer-events:none}@supports not ((backdrop-filter:blur(1px)) or (-webkit-backdrop-filter:blur(1px))){.sidebar-overlay{background:var(--impo-sidebar)}}@media(prefers-reduced-motion:reduce){.sidebar-overlay{transition:none}.sidebar-overlay[open]{animation:none}}@media(max-width:959px){.astryx-app-shell-sidenav{display:none!important}}.sidebar-conversations{display:flex;flex-direction:column;flex-shrink:0;margin-top:var(--spacing-5)}.sidebar-conversations-heading{margin:0;padding:var(--spacing-1) var(--spacing-3);font-family:inherit;font-size:var(--impo-caption-size);font-weight:var(--font-weight-normal);line-height:var(--impo-label-leading);letter-spacing:-.01em;color:var(--color-text-secondary)}.sidebar-conversations-list{list-style:none;margin:var(--spacing-1) 0 0;padding:0;display:flex;flex-direction:column;gap:1px;min-width:0}.sidebar-conversation-line{display:flex;align-items:center;gap:var(--spacing-2);width:100%;min-width:0}.sidebar-conversation-line>.unread-count{flex-shrink:0}.sidebar-conversation-trigger{width:14px;height:14px;flex-shrink:0;margin-inline-start:auto;color:var(--color-text-secondary);opacity:.7}.sidebar-conversation-title{position:relative;flex:0 1 auto;min-width:0;overflow:hidden;letter-spacing:-.01em}.sidebar-conversation-skeleton{display:flex;align-items:center;min-height:var(--impo-sidebar-task-height);padding:0 var(--spacing-3)}.sidebar-conversation-skeleton span{flex:0 1 62%;height:12px;border-radius:4px;background:light-dark(#0000000f,#ffffff17)}.sidebar-conversations-note{display:flex;align-items:center;flex-wrap:wrap;gap:var(--spacing-2);padding:var(--spacing-2) var(--spacing-3);font-size:var(--impo-caption-size);color:var(--color-text-secondary)}.sidebar-item-dot{position:absolute;top:-2px;right:-2px;width:6px;height:6px;border-radius:50%;background:var(--impo-unread-red);box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}.sidebar-item-count{position:absolute;top:-6px;right:-9px;min-width:15px;height:15px;padding:0 4px;border-radius:8px;background:var(--impo-unread-red);color:#fff;font-size:10px;font-weight:var(--font-weight-semibold,600);line-height:15px;text-align:center;box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}.impo-shell #astryx-app-shell-main{background:var(--color-background-body)}@media(min-width:960px){.impo-shell #astryx-app-shell-main{height:calc(100% - 24px);margin:12px 12px 12px 0;border-radius:4px}}.sidebar-conversation-title-static{display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.sidebar-conversation-title-moving{position:absolute;top:0;left:0;display:block;width:max-content;white-space:nowrap;opacity:0;pointer-events:none;transform:translate3d(0,0,0)}.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-static{opacity:0;transition:opacity .1s cubic-bezier(.7,0,.84,0) .45s}.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-moving{opacity:1;transform:translate3d(var(--title-shift),0,0);transition:opacity .1s cubic-bezier(.16,1,.3,1) .45s,transform var(--title-scroll-duration) linear .45s;will-change:transform}@media (prefers-reduced-motion:reduce){.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-static{opacity:1;transition:none}.sidebar-conversation:hover .sidebar-conversation-title[data-overflowing=true] .sidebar-conversation-title-moving{opacity:0;transform:none;transition:none}}.sidebar-conversations-end{height:4px;flex-shrink:0}.share-preview{position:relative;max-height:280px;overflow:hidden;padding:20px 24px;border:var(--impo-line) solid var(--color-border);border-radius:14px;background:var(--color-background-muted)}.share-preview::after{content:"";position:absolute;inset:auto 0 0;height:56px;background:linear-gradient(transparent,var(--color-background-muted))}.share-globe{width:18px;height:18px}.share-targets{padding:4px 0}.share-target{display:flex;flex-direction:column;align-items:center;gap:8px;border:0;background:none;color:var(--color-text-primary);font:inherit;font-size:13px;cursor:pointer}.share-target:disabled{opacity:.5;cursor:default}.share-target-icon{display:grid;place-items:center;width:52px;height:52px;border-radius:50%;background:var(--color-background-muted)}.share-target:hover:not(:disabled) .share-target-icon{background:var(--impo-nav-hover)}.share-target-icon svg{width:20px;height:20px}.share-url{overflow-wrap:anywhere}.shared-reply{max-width:720px;margin:0 auto;padding:32px 20px 48px;display:flex;flex-direction:column;gap:28px;min-height:100vh}.shared-reply-brand{display:inline-flex;align-items:center;gap:8px;font-weight:600;color:var(--color-text-primary);text-decoration:none}.shared-reply-title{font-size:26px;line-height:1.25;letter-spacing:-.02em;margin:0}.shared-image{max-width:100%;border-radius:12px;border:var(--impo-line) solid var(--color-border)}.shared-link-title{overflow-wrap:anywhere}.shared-reply-footer{margin-top:auto;padding-top:24px;border-top:var(--impo-line) solid var(--color-border);font-size:13px}.shared-reply-footer a{color:var(--color-text-secondary)}
.top-bar-spacer{width:44px;height:44px;flex-shrink:0}.top-bar{position:sticky;top:0;z-index:3;background:var(--color-background-body);height:var(--impo-toolbar-height);min-height:var(--impo-toolbar-height);flex-shrink:0;padding:var(--spacing-3) 28px;border-bottom:var(--impo-line) solid var(--color-border)}
.top-bar-title{position:absolute;inset-inline:120px;top:0;bottom:0;pointer-events:none;min-width:0}.top-bar-title>*{pointer-events:auto}
.top-bar-title h1,.top-bar-title b{min-width:0;font-family:var(--font-family-body);font-size:15px;line-height:1.4;font-weight:550;letter-spacing:0;white-space:normal;overflow-wrap:anywhere}
.top-bar-title small{font-size:var(--impo-meta-size);overflow-wrap:anywhere}
.top-bar .astryx-button svg{width:20px;height:20px}
.top-bar-trailing{position:relative;z-index:1;flex:none;min-width:var(--impo-control-height)}
.chat-page[data-conversation="task"]>.top-bar{display:grid;grid-template-columns:max-content minmax(0,1fr) max-content}
.chat-page[data-conversation="task"] .top-bar-title[data-agent]{position:static;transform:none;justify-self:center;align-self:center;height:calc(var(--impo-toolbar-height) - 2 * var(--spacing-2));max-width:100%}
.chat-page[data-conversation="task"] .top-bar-title h1{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
:lang(zh) .page-title{line-height:1.25;letter-spacing:normal}.settings-row .row-inner small{overflow-wrap:anywhere}
.page-title{font-size:var(--impo-page-title-size);line-height:1.13;letter-spacing:-.035em;max-width:520px}
.row{display:flex;width:100%;max-width:100%;min-height:60px;padding:var(--spacing-3);border:0;border-radius:var(--radius-element);background:transparent;color:var(--color-text-primary);font:inherit;text-align:left;text-decoration:none;cursor:pointer;transition:background-color var(--duration-fast) var(--ease-standard)}.row:hover{background:var(--color-overlay-hover)}.row:active{background:var(--color-overlay-pressed)}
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
.account-column-slot,.account-column{display:contents}#astryx-app-shell-main{display:flex;flex-direction:column}.fixture-banner{flex-shrink:0}.page{flex-shrink:0;max-width:var(--impo-column-width);margin:0 auto;padding:34px 40px;width:100%;gap:24px}.page-heading{margin:5px 0 16px}
.chip{display:inline-block;padding:0 var(--spacing-2);margin-inline-end:var(--spacing-1);border-radius:999px;border:var(--impo-line) solid var(--color-border);font-size:var(--impo-meta-size);line-height:1.7;white-space:nowrap;vertical-align:middle}.chip.error{color:#c0392b;border-color:#c0392b}.chip.warn{color:#b26a00;border-color:#b26a00}.chip.ok{color:#1e7f4f;border-color:#1e7f4f}
.timeline{list-style:none;margin:0;padding:0;width:100%}.timeline li{display:grid;grid-template-columns:9ch minmax(0,1fr);gap:var(--spacing-3);padding:var(--spacing-2) var(--spacing-2);border-bottom:var(--impo-line) solid var(--color-border);font-size:var(--impo-caption-size)}.timeline li.error{background:rgba(235,77,77,.08)}.timeline li.warn{background:rgba(178,106,0,.08)}.timeline .dot{display:inline-block;width:.5em;height:.5em;border-radius:50%;margin-inline-end:var(--spacing-2);background:var(--color-text-secondary);vertical-align:middle}.timeline .dot.temporal{background:#5b5fc7}.legend .dot{display:inline-block;width:.5em;height:.5em;border-radius:50%;margin-inline:var(--spacing-2) var(--spacing-1);background:var(--color-text-secondary);vertical-align:middle}.legend .dot.temporal{background:#5b5fc7}.crumbs{font-size:var(--impo-caption-size);color:var(--color-text-secondary)}.crumbs button{border:0;background:none;padding:0;font:inherit;color:inherit;text-decoration:underline;cursor:pointer}
.detail{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;overflow-wrap:anywhere;color:var(--color-text-secondary);font-size:var(--impo-meta-size)}.mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;overflow-wrap:anywhere}.prototype{margin:0;font-family:ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--impo-meta-size)}.muted{color:var(--color-text-secondary)}
.facts{display:grid;grid-template-columns:max-content minmax(0,1fr);gap:var(--spacing-1) var(--spacing-4);margin:0;font-size:var(--impo-caption-size)}.facts dt{color:var(--color-text-secondary)}.facts dd{margin:0;overflow-wrap:anywhere}
.checkbox{display:inline-flex;align-items:center;gap:var(--spacing-2);font-size:var(--impo-caption-size)}.list-row{padding:var(--spacing-5) 0;border-bottom:var(--impo-line) solid var(--color-border);width:100%;color:inherit}.excerpt{display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}.notice{padding:var(--spacing-3) var(--spacing-4);background:var(--color-accent-muted);border-radius:var(--radius-element);font-size:.85rem}.notice p{flex:1}.error{background:var(--color-error-muted);color:var(--color-text-error,var(--color-error))}.loading{align-items:center;gap:var(--spacing-2);color:var(--color-text-secondary)}.pulse{width:.6rem;height:.6rem;border-radius:50%;background:var(--color-accent);animation:pulse 1.4s ease-in-out infinite}.empty{width:100%;padding:60px 8px 35px;gap:22px;text-align:left}.empty-icon{width:40px;height:40px;margin-bottom:10px;color:var(--color-icon-secondary)}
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
.memory-card{display:flex;flex-direction:column;align-items:flex-start;gap:var(--spacing-2);width:100%;padding:var(--spacing-4);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container,16px);background:var(--color-background-surface);color:var(--color-text-primary);font:inherit;text-align:start;cursor:pointer}.memory-card:hover{background:var(--color-background-muted)}.memory-card h2{font-family:var(--font-family-heading);font-size:var(--impo-section-size);font-weight:var(--font-weight-medium);line-height:1.3}.memory-card ul{margin:0;padding-inline-start:var(--spacing-5);list-style:disc;color:var(--color-text-secondary);font-size:var(--impo-meta-size);display:flex;flex-direction:column;gap:var(--spacing-1)}.memory-card li{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.memory-profile{padding:var(--spacing-5)}.memory-profile-icon{color:var(--color-accent);fill:currentColor}.memory-card-action{color:var(--color-accent)}.memory-section-title{font-family:var(--font-family-heading);font-size:var(--impo-section-size);font-weight:var(--font-weight-medium);padding-inline:var(--spacing-2)}.memory-health>.astryx-stack{width:100%}.memory-health-icon{display:inline-grid;place-items:center;width:30px;height:30px;border-radius:9px;background:color-mix(in srgb,var(--color-accent-muted) 70%,transparent);color:var(--color-accent)}.memory-folders{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:var(--spacing-2)}.memory-folder{min-height:114px;justify-content:flex-end}.memory-folder svg{color:var(--color-accent);margin-block-end:auto}.memory-folder[data-empty]{opacity:.6}.memory-folder-title{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.memory-other-categories{color:var(--color-accent)}.group-task-strip{display:flex;align-items:center;gap:var(--spacing-2);width:100%;min-height:44px;padding:var(--spacing-1) var(--spacing-3);border:var(--impo-line) solid var(--color-border);border-radius:16px;background:color-mix(in srgb,var(--color-background-surface) 82%,transparent);backdrop-filter:blur(12px);color:var(--color-text-primary);font:inherit;font-size:var(--impo-meta-size);font-weight:var(--font-weight-medium,500);text-align:start;cursor:pointer}.group-task-strip-title{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.live-page{gap:var(--spacing-5);flex:1;min-height:0;overflow-y:auto}.live-working{padding:var(--spacing-3);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);background:var(--color-background-surface)}.live-working .eyebrow{color:var(--color-accent)}.call-controls{flex:none;padding:var(--spacing-3) var(--spacing-4) calc(var(--spacing-4) + env(safe-area-inset-bottom))}.call-controls small{color:var(--color-text-secondary)}.astryx-button.call-control{width:64px;height:64px;border-radius:50%;background:var(--color-background-muted);color:var(--color-text-primary)}.astryx-button.call-control svg{width:24px;height:24px}.astryx-button.call-control.muted{background:var(--color-text-primary);color:var(--color-background-body)}.astryx-button.call-control.end,.astryx-button.call-control.end:hover:not(:disabled){background:#CC382E;color:#fff;border-color:#CC382E}.astryx-button.call-control.end svg{transform:rotate(135deg)}.live-stage{width:100%;padding:var(--spacing-5) 0 var(--spacing-2);text-align:center}.live-stage>small{min-height:1.2em}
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
.file-type-tile{flex:none;inline-size:42px;block-size:42px;border-radius:var(--radius-element);color:white}
.file-card{inline-size:min(100%,22.5rem);min-inline-size:0}
.file-card>.astryx-button{border-radius:16px}
.file-card>.astryx-button>span>span:has(>.file-card-body){flex:1 1 auto}
.file-card-content{inline-size:100%;min-inline-size:0;white-space:normal}
.file-card-body{inline-size:100%;min-inline-size:0;gap:8px}
.file-card-page{inline-size:100%;block-size:150px;overflow:hidden;border-radius:10px;background:var(--color-background-muted)}
.file-card-page img{align-self:start;inline-size:100%;block-size:150px;object-fit:cover;object-position:top}
.file-card-text{flex:1;min-inline-size:0}
.file-card-name{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;overflow-wrap:anywhere}
.brand-mark.agent-mark{width:24px;height:24px;border-radius:28%;border:var(--impo-line) solid var(--impo-edge)}.brand-mark.agent-mark .impo-mark{width:11px;height:18px}
.chat-history-region{flex:1;min-height:0;overflow:auto}
.virtual-history{position:relative;height:100%;min-height:0}
.cml-root{position:relative;height:100%;width:100%;overflow:hidden}.cml-first-frame{position:absolute;inset:0;display:flex;flex-direction:column;justify-content:flex-end;overflow:hidden;pointer-events:none}.cml-first-frame[data-align=start]{justify-content:flex-start}.cml-first-frame>*{flex:none}
.cml-root>[data-virtuoso-scroller]{overflow-x:hidden}
.cml-sticky-overlay{position:absolute;inset-inline:0;z-index:2;pointer-events:none}
.cml-sticky-overlay>*{pointer-events:auto}.cml-sticky-top{top:0}.cml-sticky-bottom{bottom:0}
.chat-content-width{width:100%;max-width:var(--impo-reading-width);margin-inline:auto}
.virtual-message-row{max-width:calc(var(--impo-reading-width) + 80px);padding:22px 40px 0;min-width:0}
.history-bottom-space{height:30px}
.virtual-history [data-virtuoso-scroller]{overflow-anchor:none}
.virtual-message-row[data-time-label]{padding-block-start:var(--spacing-3)}
.time-label{padding-block-end:var(--spacing-2);color:var(--color-text-secondary);font-size:var(--impo-meta-size);line-height:1.5;font-weight:400;white-space:nowrap;user-select:none}
.time-label time{padding:var(--spacing-1) var(--spacing-3);border-radius:var(--radius-full);background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge)}
.group-event{padding-block-end:var(--spacing-2);color:var(--color-text-secondary);font-size:var(--impo-meta-size);line-height:1.5;text-align:center;user-select:none}
.group-event span{max-width:min(100%,32rem);padding:var(--spacing-1) var(--spacing-3);border-radius:var(--radius-full);background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge)}
.message-day{justify-content:center;color:var(--color-text-secondary);font-size:11px;line-height:1.5;font-weight:400;padding-block-end:22px;user-select:none}
.message-day.new-messages{color:var(--color-text-accent);font-weight:500}.new-messages::before,.new-messages::after{content:"";flex:1;height:var(--impo-line);background:color-mix(in srgb,var(--color-accent) 40%,transparent)}
/* Gadget conversation (contracts/gadget-conversation.md): events and Live sessions are muted lines; spoken words carry a caption. */
.virtual-message-row[data-quiet]{padding-block-start:0;min-height:1px}
.message[data-image-reveal]{outline:var(--impo-line) solid var(--color-accent);outline-offset:var(--spacing-1);border-radius:var(--radius-container)}
.message.other[data-mentions-me] .user-text{background:var(--color-accent-muted)}
.user-text .message-mention{font-weight:600}.message.other .user-text .message-mention{color:var(--color-text-accent,var(--color-accent))}
.message-face-open{flex-shrink:0;border-radius:50%}
.message-face-hold{display:inline-flex;flex-shrink:0;-webkit-touch-callout:none;user-select:none;touch-action:manipulation}
.mention-jump{position:absolute;top:var(--spacing-3);inset-inline:0;padding-inline:var(--spacing-3);pointer-events:none;z-index:2}.mention-jump>button{pointer-events:auto;border-radius:var(--radius-full);color:var(--impo-unread-red)}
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
.history-notice>small{padding:var(--spacing-1) var(--spacing-3);border-radius:var(--radius-full);background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);box-shadow:var(--shadow-low)}
.history-notice[data-raised]{bottom:calc(var(--spacing-3) + var(--impo-control-height) + var(--spacing-2))}
@media(max-width:767px){.virtual-message-row{padding-inline:var(--spacing-4)}}

.message{max-width:100%;min-width:0}
.message.user{align-self:flex-end;max-width:90%}
.message.agent{align-self:stretch}
.message-main{min-width:0;flex:1}
.message-body,.markdown{min-width:0}
@media (pointer:coarse){[data-message-context-menu] .message-body,[data-message-context-menu] .user-text{user-select:none;-webkit-touch-callout:none}}
[data-message-context-menu][data-selecting],[data-message-context-menu][data-selecting] .message-body,[data-message-context-menu][data-selecting] .user-text{-webkit-user-select:text!important;user-select:text!important;-webkit-touch-callout:default}
/* With a mouse, message text selects like page text; a right click on a selection keeps the browser's menu.
   Astryx ContextMenu sets user-select:none on its trigger with a raised specificity, so this needs !important. */
@media (pointer:fine){[data-message-context-menu]{-webkit-user-select:text!important;user-select:text!important}}
/* The reader's own words (contracts/family.md, Own message colour): the green bubble holds only the words; files follow under it, trailing. */
.message.user .message-body{align-items:flex-end}
.message.user .user-text{max-width:100%;background:var(--impo-own-bubble);color:var(--impo-on-own-bubble);border-radius:21px 21px 5px 21px;padding:10px 15px}
.message.user .message-body{position:relative}
.outgoing-sending{position:absolute;inset-inline-end:100%;bottom:14px;margin-inline-end:var(--spacing-2);display:flex;color:var(--color-text-secondary);pointer-events:none}
.outgoing-spinner{display:block;width:14px;height:14px;border-radius:50%;border:2px solid currentColor;border-inline-end-color:transparent;animation:live-spin .9s linear infinite}
@media (prefers-reduced-motion:reduce){.outgoing-spinner{animation:none;opacity:.6}}
.message[aria-busy=true] .message-actions,.message:has(.outgoing-failed) .message-actions{visibility:hidden}
.outgoing-failed{bottom:10px;pointer-events:auto}
.outgoing-anchor{position:relative;display:flex;flex-direction:column;align-items:inherit;max-width:100%}
.outgoing-anchor>.outgoing-sending{top:50%;bottom:auto;transform:translateY(-50%)}
.outgoing-anchor[data-first=image]>.outgoing-sending{top:52px}
.outgoing-anchor[data-first=file]>.outgoing-sending{top:28px}
.outgoing-failed-reason{overflow-wrap:anywhere}
.outgoing-failed-mark{display:grid;place-items:center;width:20px;height:20px;padding:0;border:0;border-radius:50%;background:var(--impo-unread-red);color:#fff;font-size:13px;font-weight:700;line-height:1;cursor:pointer}
.message.user .user-text::selection{background:color-mix(in srgb,var(--impo-on-own-bubble) 30%,transparent)}
/* Someone else's message (contracts/family.md, Others' messages on the left): 36 px picture, 8 px, then the name, 4 px and a card-coloured bubble whose small corner points at the picture. */
.message.other{align-self:flex-start;max-width:calc(100% - 40px)}
.message.other>.message-main{gap:4px}
.message.other .message-body{align-items:flex-start}
.message.other .user-text{max-width:100%;background:var(--color-background-surface);border-radius:21px;border-start-start-radius:5px;padding:10px 15px}
.message-face{width:36px;height:36px;color:var(--color-icon-secondary)}.message-face svg{width:18px;height:18px}
.user-text{white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--impo-chat-text-size);line-height:var(--impo-chat-leading);user-select:text}
/* Links in a person's words (contracts/message-actions.md, Message text): underlined; the bubble's own text colour on the green bubble, the accent on someone else's. */
.user-text a{color:var(--color-text-accent);text-decoration:underline;text-underline-offset:.15em;-webkit-touch-callout:none}
.message.user .user-text a{color:inherit}
.message-show-all{display:block;min-height:44px;margin-bottom:-10px;padding:0;border:0;background:none;color:var(--color-text-accent);font:inherit;font-size:.9em;font-weight:600;cursor:pointer;-webkit-user-select:none;user-select:none}
.message.user .message-show-all{color:inherit}
.full-message-text{margin:0;white-space:pre-wrap;overflow-wrap:anywhere;color:var(--color-text-primary);font-size:var(--impo-chat-text-size);line-height:var(--impo-chat-leading);-webkit-user-select:text;user-select:text}
.full-message-text a{color:var(--color-text-accent);text-decoration:underline;text-underline-offset:.15em}
.message-quote{max-width:100%;margin:0;padding:6px 10px;border-radius:8px;background:var(--color-background-muted);color:var(--color-text-secondary);font-size:var(--impo-caption-size);line-height:var(--impo-label-leading)}
.message-quote-text{overflow:hidden;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow-wrap:anywhere}
.message.agent>.message-main{gap:22px}
.group-ask-badge{align-self:flex-start;padding:2px 7px;border-radius:var(--radius-full);background:var(--color-accent-muted);color:var(--color-text-accent);font-size:var(--impo-meta-size);font-weight:600}
.message.user .group-ask-badge{align-self:flex-end}
.message.group-agent-reply{border-inline-start:3px solid var(--color-accent);padding-inline-start:9px}
.message.group-agent-reply>.message-main{gap:var(--spacing-2)}
.message-author{display:block;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:12px;line-height:16px;color:var(--color-text-secondary)}
.message-actions{min-height:var(--impo-control-height);color:var(--color-text-secondary);transition:opacity var(--duration-fast) ease-out}
.message-actions time{font-size:var(--impo-meta-size);color:var(--color-text-secondary)}
.message .task-result-link{align-self:flex-start;min-inline-size:0;max-inline-size:100%;margin-inline-start:calc(var(--spacing-2) * -1);color:var(--color-text-secondary);font-size:var(--impo-meta-size)}
.message .task-result-link:is(:hover,:focus-visible){color:var(--color-text-primary)}
@media (pointer:coarse){.message .task-result-link{min-block-size:calc(var(--spacing-10) + var(--spacing-1))}}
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
.trace-line{min-width:0;max-width:100%}.trace-id{display:flex;min-width:0;white-space:nowrap}.trace-head{overflow:hidden;text-overflow:ellipsis;min-width:0}.trace-tail{flex-shrink:0}
/* Debug mode's readout matches the iOS and Android overlays: white monospace on translucent black. */
.performance-overlay{position:fixed;z-index:2147483647;left:4px;top:50%;transform:translateY(-50%);margin:0;padding:3px 5px;border-radius:8px;background:rgba(0,0,0,.55);color:#fff;font-family:var(--font-family-code);font-size:10px;line-height:13px;font-variant-numeric:tabular-nums;white-space:pre;pointer-events:none;user-select:none}
.visually-hidden{position:absolute;width:var(--impo-line);height:var(--impo-line);padding:0;margin:calc(-1 * var(--impo-line));overflow:hidden;clip-path:inset(50%);white-space:nowrap;border:0}
.message-parts{max-inline-size:100%;min-inline-size:0}
.message-parts:empty{display:none}
.delivered-image-grid{display:flex;flex-wrap:wrap;gap:8px;align-items:flex-start}
.message.user .delivered-image-grid{justify-content:flex-end}
.delivered-thumbnail{position:relative;width:104px;height:104px;flex:0 0 104px}
.delivered-thumbnail-progress{position:absolute;inset:0;display:grid;place-items:center;border-radius:12px;background:color-mix(in srgb,#000 35%,transparent);color:#fff;pointer-events:none}
.delivered-thumbnail-image{display:block;width:104px;height:104px;max-width:none;object-fit:cover}
.delivered-thumbnail-placeholder{width:104px;height:104px}
.video-mark{position:absolute;inset-inline-start:6px;inset-block-end:6px;display:inline-flex;align-items:center;gap:3px;padding:2px 6px;border-radius:999px;background:#00000099;color:#fff;font-size:12px;line-height:16px;font-variant-numeric:tabular-nums;pointer-events:none}
.video-mark svg{width:12px;height:12px;fill:currentColor}
.video-mark.is-compact{inset-inline-start:3px;inset-block-end:3px;padding:1px 4px;font-size:10px;line-height:14px}
.video-mark.is-compact svg{width:9px;height:9px}
.delivered-full-video{display:block;width:100%;height:100%;min-height:0;object-fit:contain;background:transparent}
.composer-attachment-row{flex-wrap:nowrap;overflow-x:auto;max-width:100%;scrollbar-width:thin}
.composer-above{margin-block-end:var(--spacing-2)}.composer-above:empty{display:none}
.attachment .attachment-failed{width:16px;height:16px;flex:none;color:var(--impo-unread-red)}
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
.mention-menu{position:absolute;z-index:30;display:flex;flex-direction:column;width:max-content;min-width:min(180px,100%);max-width:min(340px,100%);padding:4px;background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);border-radius:12px;box-shadow:0 12px 32px -8px light-dark(#1E302633,#00000080),0 2px 6px light-dark(#1E30260F,#00000033)}
.mention-menu{max-height:min(320px,50dvh);overflow-y:auto}
.mention-choice{justify-content:flex-start;min-width:0;min-height:36px;padding:0 12px 0 8px;border-radius:8px;font-size:var(--impo-caption-size);text-align:start}
.mention-choice-content{display:flex;align-items:center;gap:var(--spacing-2);min-width:0}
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
.composer-video-status{text-align:end;font-variant-numeric:tabular-nums}
.composer-video-progress{color:inherit;font-size:11px;line-height:1;font-variant-numeric:tabular-nums}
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
.device-request-title{font-size:19px}.connection-status{color:var(--color-text-secondary)}
.connection-check{color:var(--color-success);flex:none}
.message .markdown{font-size:var(--impo-chat-text-size);line-height:var(--impo-chat-reply-leading)}
.markdown>*+*{margin-top:var(--spacing-4)}
.markdown :is(p,ul,ol,li,blockquote){font-size:inherit;line-height:inherit}
.markdown p{overflow-wrap:anywhere}
.markdown :is(h1,h2,h3,h4,h5,h6){font-family:var(--font-family-heading);font-weight:500;line-height:1.3;letter-spacing:-.015em;overflow-wrap:anywhere}
.markdown :is(h1,h2,h3,h4,h5,h6):not(:first-child){margin-top:21px}
.markdown h1{font-size:23px;line-height:1.22;letter-spacing:-.025em}
.markdown h2,.markdown h3{font-size:19px}
.markdown :is(h4,h5,h6){font-size:16px;font-weight:600;letter-spacing:0}
.message .markdown h1{font-size:1.4375em}.message .markdown :is(h2,h3){font-size:1.1875em}.message .markdown :is(h4,h5,h6){font-size:1em}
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
.debug-network-totals{display:flex;flex-wrap:wrap;gap:var(--spacing-4);margin:0}
.debug-network-totals div{display:grid;gap:var(--spacing-1)}
.debug-network-totals dt{font-size:var(--impo-caption-size);color:var(--color-text-secondary)}
.debug-network-totals dd{margin:0;font-variant-numeric:tabular-nums}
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
.reply-chips{min-width:0}.reply-chips .impo-text-button{max-width:100%;min-width:0}
.reply-link{display:inline;margin:0;padding:0;border:0;background:none;font:inherit;line-height:inherit;text-align:inherit;color:var(--color-text-accent);text-decoration:underline;text-underline-offset:.2em;overflow-wrap:anywhere}
.markdown hr{border:0;border-top:var(--impo-line) solid var(--color-border);margin-block:var(--spacing-7)}
.katex-display{max-width:100%;overflow-x:auto;overflow-y:hidden;margin-block:.5em;padding-block:.5em}
.composer-region{min-width:0;background:var(--color-background-body)}
.attachment-panel{max-width:100%;overflow-x:auto;flex-wrap:nowrap}
.attachment-panel-tile{flex:1 0 0;min-width:var(--impo-control-height);min-height:calc(var(--impo-control-height) + var(--spacing-3));padding-inline:var(--spacing-1)}
.attachment-panel-tile-content{display:flex;flex-direction:column;align-items:center;gap:var(--spacing-1);white-space:normal;overflow-wrap:anywhere;text-align:center;font-size:var(--impo-caption-size);line-height:var(--impo-label-leading)}
.attachment-panel-tile-content svg{width:var(--spacing-5);height:var(--spacing-5)}
.sticker{position:relative;display:inline-flex;align-items:center;justify-content:center;flex-shrink:0}
.sticker-player{position:absolute;inset:0}
.sticker-player svg{width:100%!important;height:100%!important}
.sticker-emoji{line-height:1}
.sticker-placeholder{width:100%;height:100%;border-radius:var(--radius-container,16px);background:var(--color-background-muted,var(--impo-glass))}
.sticker-fallback{display:inline-flex;flex-direction:column;align-items:center;gap:var(--spacing-1);padding:var(--spacing-3);text-align:center}
.sticker-viewer{width:min(90vw,72dvh);aspect-ratio:1}
.sticker-viewer-zoom{width:min(180vw,144dvh)}
.message.user .message-body>.sticker,.message.other .message-body>.sticker{align-self:flex-start}
.message.user:not(.other) .message-body>.sticker{align-self:flex-end}
.sticker-panel{border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container,16px);background:var(--color-background-surface);overflow:hidden}
.sticker-panel-state{height:100%}
.sticker-popover .sticker-panel{border:0;border-radius:0}
.composer-mic{touch-action:none;-webkit-user-select:none;user-select:none}
.sticker-tabs{display:flex;align-items:center;gap:2px;padding:4px 6px;overflow-x:auto;scrollbar-width:none;border-bottom:var(--impo-line) solid var(--color-border);flex-shrink:0}
.sticker-grid{position:relative;flex:1;min-height:0;overflow-y:auto;padding:0 8px;overscroll-behavior:contain}
.sticker-shelf-title{display:flex;flex-direction:column;gap:2px;padding:10px 6px 4px}
.sticker-made-empty{color:var(--color-text-tertiary,var(--color-text-secondary))}
.sticker-shelf-name{flex:1}
.sticker-notice{position:fixed;top:16px;left:50%;transform:translateX(-50%);z-index:1000;padding:8px 14px;border-radius:999px;background:var(--color-background-raised,var(--color-background));border:var(--impo-line) solid var(--color-border);box-shadow:0 4px 16px rgb(0 0 0 / 12%);font-size:var(--impo-caption-size);pointer-events:none}
.sticker-manage-grid{display:grid;grid-template-columns:repeat(auto-fill,76px);gap:8px;max-height:50dvh;overflow-y:auto}
.sticker-manage-cell{position:relative;border-radius:16px}
.sticker-manage-cell[data-selected]{background:var(--color-background-hover,var(--color-border))}
.sticker-manage-mark{position:absolute;top:4px;right:4px;display:flex;color:var(--color-text-secondary)}
.sticker-manage-mark svg{width:18px;height:18px}
.sticker-cells{display:grid}
.sticker-cell .sticker{margin:auto}
.reply-sticker{margin-block:var(--spacing-2)}
.sticker-credit{display:block;padding:12px 6px 16px;font-size:11px;color:var(--color-text-tertiary,var(--color-text-secondary))}
.composer-region{position:relative}
.composer-inline-notices{max-block-size:50dvh;overflow-y:auto;overscroll-behavior-y:contain}
.composer-inline-notices:empty{display:none}
.composer-inline-notices>*{flex-shrink:0;overflow-wrap:anywhere}
.composer-hold-area{position:relative;min-width:0}
.composer-hold-area[data-mode=voice]{touch-action:none;-webkit-user-select:none;user-select:none}
.skill-command-list{position:absolute;z-index:30;inset-inline:0;inset-block-end:calc(100% + var(--spacing-2));max-block-size:40dvh;overflow:auto;overscroll-behavior:contain;background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);box-shadow:var(--shadow-med)}
.skill-command-choice{flex-shrink:0;min-inline-size:0;text-align:start}
.skill-command-choice[data-active]{background:var(--color-accent-muted)}
.skill-command-text{min-inline-size:0;inline-size:100%}
.skill-command-text>strong,.skill-command-text>small{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.composer-input{position:relative}
.composer-key-hint{display:inline-block;vertical-align:bottom;color:var(--impo-text-tertiary);font-weight:var(--font-weight-normal,400);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;min-width:0;max-width:100%}
.composer-input>.composer-key-hint{position:absolute;inset-block-start:calc((var(--impo-composer-editor-height) - var(--impo-composer-leading)) / 2);inset-inline:var(--spacing-1);font-size:var(--impo-composer-text-size);line-height:var(--impo-composer-leading);pointer-events:none}
.composer-key{display:inline-block;margin-inline:.2em;padding:0 .45em;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-inner);background:var(--color-background-muted);color:var(--color-text-secondary);font:inherit;font-size:.8em;line-height:1.6;vertical-align:.08em}
:root{--voice-bg:var(--color-background-popover);--voice-fg:var(--color-text-primary);--voice-muted:var(--color-text-secondary);--voice-border:var(--color-border);--voice-accent:var(--color-accent);--voice-danger:var(--color-error);--voice-radius:var(--radius-container);--voice-shadow:var(--shadow-med)}
.voice-recovery{display:flex;align-items:center;gap:var(--spacing-2);flex-wrap:wrap}
.voice-hold,.voice-words{--hold-ink:light-dark(#1F2B5C,#EDF0FF);--hold-quiet:light-dark(#46538A,#B9C3EC);--hold-card:light-dark(#F8FAFFE0,#1C2450E0);--hold-edge:light-dark(#FFFFFFF2,#8FA4FF4D);--hold-quiet-fill:light-dark(#FFFFFFB8,#8FA4FF33);--hold-blue:light-dark(#3D74FF,#86B0FF);--hold-indigo:light-dark(#6A5AF0,#A596FF);--hold-cancel:light-dark(#D93A52,#FF9AA5);--hold-cancel-card:light-dark(#FFF0F1F0,#3A1B2EF0);--hold-fill:linear-gradient(135deg,#3D74FF,#6A5AF0);--hold-cancel-fill:linear-gradient(135deg,#F0525F,#D93A52);--hold-shadow:0 10px 28px light-dark(#6A5AF033,#0000004D);inline-size:100%;block-size:100%;max-inline-size:none;max-block-size:none;margin:0;padding:0;border:0;color:var(--hold-ink);background:linear-gradient(light-dark(#EFF3FFA8,#10142AA8),light-dark(#DCE6FFED,#161D42ED) 50%,light-dark(#C3CFFF,#2A3680));backdrop-filter:blur(14px)}
.voice-hold{position:fixed;inset:0;z-index:1000;overflow:hidden;-webkit-user-select:none;user-select:none;-webkit-touch-callout:none;touch-action:none}
.voice-hold[data-stage=tooShort],.voice-hold[data-stage=empty]{display:grid;place-items:center;background:none;backdrop-filter:none;pointer-events:none}
.voice-hold-short{padding:var(--spacing-5) var(--spacing-6);border:1px solid var(--hold-edge);border-radius:24px;background:var(--hold-card);box-shadow:var(--hold-shadow);backdrop-filter:blur(14px);font-size:var(--font-size-base)}
.voice-hold-short svg{color:var(--hold-indigo)}
.voice-hold-glow{position:absolute;inset-block-start:38%;inset-inline-start:50%;inline-size:380px;block-size:380px;translate:-50% -50%;scale:calc(.82 + .4 * var(--voice-level,0));border-radius:50%;opacity:.42;background:radial-gradient(closest-side,var(--hold-indigo),color-mix(in srgb,var(--hold-indigo) 33%,transparent) 50%,transparent);transition:scale .18s ease-out;pointer-events:none}
.voice-hold[data-zone=cancel] .voice-hold-glow{background:radial-gradient(closest-side,var(--hold-cancel),color-mix(in srgb,var(--hold-cancel) 33%,transparent) 50%,transparent)}
.voice-hold-bubble{position:absolute;inset-block-start:38%;inset-inline-start:50%;translate:-50% -50%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:var(--spacing-2);box-sizing:border-box;min-inline-size:220px;max-inline-size:min(calc(100vw - 56px),420px);min-block-size:78px;padding:var(--spacing-4) var(--spacing-5);border:1px solid var(--hold-edge);border-radius:28px;background:var(--hold-card);box-shadow:var(--hold-shadow);transition:background-color .15s ease}
.voice-hold-bubble[data-cancelling]{min-inline-size:132px;border-color:color-mix(in srgb,var(--hold-cancel) 35%,transparent);background:var(--hold-cancel-card);color:var(--hold-cancel)}
.voice-hold-bubble p{margin:0;inline-size:100%;max-block-size:7.2em;overflow:hidden;display:flex;flex-direction:column;justify-content:flex-end;overflow-wrap:anywhere;white-space:pre-wrap;font-size:18px;line-height:1.4}
.voice-hold-wave{display:flex;align-items:center;gap:3px;block-size:34px}
.voice-hold-wave i{inline-size:4px;border-radius:2px;background:color-mix(in srgb,var(--hold-indigo) var(--voice-across,0%),var(--hold-blue));transition:height .08s linear}
.voice-hold-bubble[data-cancelling] .voice-hold-wave i{background:var(--hold-cancel)}
.voice-hold-zones{position:absolute;inset-inline:0;inset-block-end:calc(178px + env(safe-area-inset-bottom));block-size:120px}
.voice-hold-zone{position:absolute;inset-block-end:0;left:calc(var(--voice-hold-center,50%) - 150px);inline-size:140px;display:flex;flex-direction:column;align-items:center;gap:var(--spacing-3);text-align:center;color:var(--hold-quiet)}
.voice-hold-zone[data-zone=text]{left:calc(var(--voice-hold-center,50%) + 10px)}
.voice-hold-zone span{font-size:var(--font-size-sm)}
.voice-hold-zone i{display:grid;place-items:center;inline-size:72px;block-size:72px;border-radius:50%;background:var(--hold-quiet-fill);color:var(--hold-ink);transition:scale .15s ease}
.voice-hold-zone svg{inline-size:28px;block-size:28px}
.voice-hold-zone[data-active]{color:var(--hold-ink)}
.voice-hold-zone[data-active] i{background:var(--hold-fill);color:#fff;scale:1.15}
.voice-hold-zone[data-zone=cancel][data-active] i{background:var(--hold-cancel-fill)}
.voice-hold-send{position:absolute;left:clamp(min(50vw,188px),var(--voice-hold-center,50%),calc(100vw - min(50vw,188px)));inset-block-end:0;translate:-50%;inline-size:min(calc(100vw - 56px),320px);display:flex;flex-direction:column;align-items:center;gap:var(--spacing-3);font-size:var(--font-size-sm);text-align:center}
.voice-hold-send[data-placed]{left:var(--voice-send-left);right:var(--voice-send-right);inline-size:auto;translate:none}
.voice-hold-send[data-placed] i{margin-block-end:var(--voice-send-bottom,calc(70px + env(safe-area-inset-bottom)))}
@media(prefers-reduced-motion:no-preference){.voice-hold-send[data-placed]{animation:voice-send-grow .24s cubic-bezier(.2,.8,.2,1)}}
@keyframes voice-send-grow{from{left:var(--voice-send-from-left);right:var(--voice-send-from-right)}}
.voice-hold-send span{min-block-size:1.4em}
.voice-hold-send i{display:grid;place-items:center;inline-size:100%;block-size:60px;margin-block-end:calc(70px + env(safe-area-inset-bottom));border-radius:30px;background:var(--hold-quiet-fill);color:var(--hold-quiet)}
.voice-hold-send svg{inline-size:24px;block-size:24px}
.voice-hold[data-zone=send] .voice-hold-send i{background:var(--hold-fill);color:#fff;box-shadow:0 8px 24px #6A5AF059}
.voice-hold-stop{position:absolute;inset-block-end:calc(60px + env(safe-area-inset-bottom));inset-inline-start:50%;translate:-50%}
.voice-words{outline:none}
.voice-words[open]{display:grid;place-items:center}
.voice-words::backdrop{background:none}
.voice-words-content{box-sizing:border-box;inline-size:min(100%,520px);padding:28px}
.voice-words .voice-words-bubble{position:static;translate:none;inline-size:100%;max-inline-size:none;align-items:stretch;border-radius:24px}
.voice-words-bubble p{max-block-size:40dvh;overflow-y:auto;display:block}
.voice-words-bubble textarea{min-block-size:48px;max-block-size:40dvh;color:inherit;background:transparent}
.voice-words-content .impo-text-button{border-radius:22px;background:var(--hold-quiet-fill);color:var(--hold-ink)}
.voice-words-content .impo-text-button.primary{background:var(--hold-fill);color:#fff}
.voice-message{max-width:100%}
.message.user .voice-message{align-items:flex-end}
.message.other .voice-message{align-items:flex-start}
.voice-note.voice-note{justify-content:flex-start;max-width:100%;min-height:44px;padding-inline:14px;border-radius:21px;border-start-start-radius:5px;background:var(--color-background-surface);color:var(--color-text-primary)}
.message.user .voice-note.voice-note{justify-content:flex-end;border-radius:21px 21px 5px 21px;background:var(--impo-own-bubble);color:var(--impo-on-own-bubble)}
.voice-note-face{display:flex;align-items:center;gap:var(--spacing-2);font-variant-numeric:tabular-nums}
.message.user .voice-note-face{flex-direction:row-reverse}
.voice-note-unsaved{font-size:var(--font-size-sm)}
.voice-note-waves{display:flex;align-items:center;gap:3px;block-size:18px}
.voice-note-waves i{inline-size:3px;block-size:6px;border-radius:2px;background:currentColor}
.voice-note-waves i:nth-child(2){block-size:12px}
.voice-note-waves i:nth-child(3){block-size:18px}
.message.user .voice-note-waves{flex-direction:row-reverse}
.voice-note[data-phase=playing] .voice-note-waves i{animation:voice-note-wave .9s ease-in-out infinite}
.voice-note[data-phase=playing] .voice-note-waves i:nth-child(2){animation-delay:.15s}
.voice-note[data-phase=playing] .voice-note-waves i:nth-child(3){animation-delay:.3s}
@keyframes voice-note-wave{50%{opacity:.25}}
.voice-note-dot{flex:none;inline-size:8px;block-size:8px;border-radius:50%;background:var(--impo-unread-red)}
@media (prefers-reduced-motion:reduce){.voice-note .voice-note-waves i{animation:none!important}.voice-hold *{transition:none!important}.voice-hold .voice-hold-glow{scale:.82}}
@media (max-height:520px){.voice-hold-bubble,.voice-hold-glow{inset-block-start:22%}.voice-hold-zones{inset-block-end:120px}.voice-hold-send i{block-size:48px;margin-block-end:32px}}
.live-picker{gap:var(--spacing-1)}.live-picker .row{width:100%}
/* A phone-width row keeps one line for the draft; the panel still has Camera. */
@media(max-width:479px){.composer-camera{display:none}}
.camera-dialog video.camera-preview{display:block;width:100%;max-height:60dvh;aspect-ratio:4/3;object-fit:cover;border-radius:var(--radius-element);background:#000}
.camera-preview[data-facing=user]{transform:scaleX(-1)}
.composer-icon{width:var(--impo-composer-icon-size);height:var(--impo-composer-icon-size)}
.composer-attach-icon{width:calc(var(--impo-composer-icon-size) + var(--impo-line));height:calc(var(--impo-composer-icon-size) + var(--impo-line))}
.message-composer.is-asking-agent:not(.is-recording){border-color:var(--color-accent);background-color:color-mix(in srgb,var(--impo-glass) 85%,var(--color-accent-muted))}
.message-composer.is-asking-agent:not(.is-recording):focus-within{outline-color:var(--color-accent)}
.message-composer.is-hold-button:not(.is-recording){border-color:color-mix(in srgb,var(--color-on-accent) 14%,var(--color-accent));background:var(--color-accent);box-shadow:var(--shadow-med)}
.is-hold-button:not(.is-recording) .astryx-button:not([popover] *){--color-icon-primary:var(--color-on-accent);--color-text-primary:var(--color-on-accent);--color-overlay-hover:color-mix(in srgb,var(--color-on-accent) 12%,transparent)}
.is-hold-button:not(.is-recording) .astryx-button.composer-hold:hover{background:none}
.summon-mark{position:relative;display:inline-grid;place-items:center;flex:none;width:var(--impo-composer-mark-size);height:var(--impo-composer-mark-size);border-radius:var(--radius-full);background:light-dark(#fff,#f3f1ec);box-shadow:inset 0 0 0 2px var(--color-accent)}
.summon-mark[data-state=off]{background:var(--color-background-muted);box-shadow:none}
.summon-mark .impo-mark{width:calc(var(--impo-composer-mark-size) * 13 / 34);height:calc(var(--impo-composer-mark-size) * 10 / 17)}
.summon-mark-static{display:inline-grid;place-items:center;flex:none;width:var(--impo-composer-editor-height);height:var(--impo-composer-editor-height)}
.summon-mark[data-state=off] :is(.impo-mark-body,.impo-mark-dot){background:var(--color-icon-secondary);mask:var(--impo-layer) center/contain no-repeat}
.summon-mark-badge{position:absolute;inset-inline-end:-3px;inset-block-end:-3px;display:grid;place-items:center;width:15px;height:15px;background:var(--color-accent);color:var(--color-on-accent);border-radius:var(--radius-full)}
.summon-mark-badge svg{width:60%;height:60%}
@media(prefers-reduced-motion:no-preference){.summon-mark[data-state=on] .impo-mark-dot{animation:summon-dot 220ms ease-in-out}}
@keyframes summon-dot{40%{transform:translateY(-14%)}}
.group-ask-hint,.group-agent-intro{margin-block-end:var(--spacing-2);padding:var(--spacing-3);color:var(--color-text-primary);background:var(--color-background-popover);border:var(--impo-line) solid var(--color-accent);border-radius:var(--radius-container);box-shadow:var(--shadow-low);font-size:var(--impo-caption-size)}
.composer-overlays{position:absolute;inset-inline:0;inset-block-end:calc(100% + var(--spacing-2));z-index:3;display:flex;flex-direction:column;align-items:flex-start;gap:var(--spacing-2);pointer-events:none}
.composer-overlays>.group-ask-hint{align-self:stretch;overflow-wrap:anywhere}
.chat-page:has(.composer-overlays>.connection-status) .history-jump{bottom:calc(var(--spacing-3) + var(--impo-control-height) + var(--spacing-2))}
.chat-page[data-conversation]{position:relative}
.chat-header-status{position:absolute;inset-inline:0;inset-block-start:var(--impo-toolbar-height);z-index:5;pointer-events:none}
.chat-header-status[data-phone]{inset-block-start:0}
.composer-overlays>.connection-status,.chat-header-status>.connection-status{pointer-events:auto;padding:var(--spacing-1) var(--spacing-3);background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-full);box-shadow:var(--shadow-low)}
.group-agent-intro{position:relative;max-width:380px;margin-inline-start:var(--spacing-2)}
.group-agent-intro::after{content:"";position:absolute;inset-block-end:-6px;inset-inline-start:var(--spacing-3);width:10px;height:10px;rotate:45deg;background:inherit;border:inherit;border-block-start:0;border-inline-start:0}
.group-agent-intro strong{font-size:var(--impo-nav-text-size)}
.composer-ask-label{display:block;white-space:normal;line-height:1.15}
.live-now{color:var(--color-success,var(--color-accent));font-weight:var(--font-weight-medium)}
@media(max-width:767px),(hover:none),(pointer:coarse){.message:is(.user,.other) .message-actions{display:none}}
@media(min-width:768px) and (hover:hover) and (pointer:fine){
  .message-actions,.message-actions :is(.copy-button,.reply-action){min-height:var(--impo-message-action-size)}
  .message-actions :is(.copy-button,.reply-action){min-width:var(--impo-message-action-size);width:var(--impo-message-action-size);height:var(--impo-message-action-size);padding:0}
  .message:is(.user,.other) .message-actions,.message.agent .message-time{opacity:0;pointer-events:none}
  .message:is(.user,.other){position:relative}.message.user .message-actions{position:absolute;inset-inline-end:100%;bottom:0;padding-inline-end:var(--spacing-2);white-space:nowrap}
  .message.other .message-actions{position:absolute;inset-inline-start:100%;bottom:0;padding-inline-start:var(--spacing-2);white-space:nowrap}
  .message:hover .message-actions,.message:focus-within .message-actions,.message .message-actions:has([data-copy-state=copied], [data-copy-state=error]){opacity:1;pointer-events:auto}
  .message:hover .message-time,.message:focus-within .message-time{opacity:1;pointer-events:auto}
}
.attachment{font-size:.8rem;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);padding:var(--spacing-1) var(--spacing-2);max-width:100%}.attachment small{min-width:0;max-width:30ch;overflow:hidden;text-overflow:ellipsis}.attachment>.astryx-button{flex-shrink:0}.step{font-size:.8rem;color:var(--color-text-secondary)}.products{overflow-x:auto;padding-bottom:var(--spacing-3);align-items:stretch}.product{width:12rem;min-width:12rem;height:auto;text-align:left;padding:var(--spacing-2);white-space:normal}.product>span{width:100%}.product img{height:11rem;width:100%;object-fit:contain;background:var(--color-background-surface)}.product small,.product strong,.product p{margin-inline:var(--spacing-3)}.product strong{font-size:.9rem;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.product p{margin-top:auto;font-weight:600}.product-placeholder{min-height:9rem;display:grid;place-content:center}.product-detail{flex:1;min-height:0;overflow-y:auto}.product-detail>img{flex-shrink:0;height:20rem;object-fit:contain;align-self:center}.product-description{white-space:pre-wrap}.product-footer{flex-shrink:0;background:var(--color-background-surface);border-top:var(--impo-line) solid var(--color-border)}.product-footer a{color:var(--color-on-accent)}.brief+.brief{padding-top:var(--spacing-3)}.feed-card p{line-height:1.55}.feed-bullets{padding-left:var(--spacing-5);list-style:disc;display:flex;flex-direction:column;gap:var(--spacing-1)}.feed-sources{margin-inline-start:calc(var(--spacing-2) * -1)}.feed-card-actions{margin-inline-start:calc(var(--spacing-2) * -1)}.feed-card-actions .chosen{color:var(--color-accent)}.feed-card-actions .chosen svg{fill:currentColor}.feed-card.lead-card{background:var(--color-accent-muted)}.feed-card h3{font-family:var(--font-family-heading);font-size:var(--impo-section-size);font-weight:var(--font-weight-medium);line-height:1.35}.feed-card ul{padding-left:var(--spacing-5);line-height:1.7}.connector-logo{display:inline-grid;place-items:center;flex:none;inline-size:var(--size-element-md);block-size:var(--size-element-md);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);background:var(--connector-logo-tint);color:var(--connector-logo-ink);font-weight:var(--font-weight-semibold);overflow:hidden}.connector-logo[data-logo]{background:#fff;padding:var(--spacing-1)}.connector-logo[data-compact]{inline-size:var(--spacing-6);block-size:var(--spacing-6);font-size:var(--impo-meta-size)}.connector-logo img{width:100%;height:100%;object-fit:contain}.avatar-choice img{display:block;position:absolute;inset:0;width:100%;height:100%;object-fit:cover}.utterance{padding:var(--spacing-4);background:var(--color-background-muted);border-radius:var(--radius-element)}.legal{font-size:12px;line-height:1.5;color:var(--color-text-secondary)}.cl-cardBox{box-shadow:none!important}.cl-card{background:var(--color-background-surface)!important}.fixture-banner{text-align:center;background:var(--impo-peach);font-size:.7rem}.mobile-header,.mobile-dock{display:none}.tabs{border-bottom:var(--impo-line) solid var(--color-border);padding-bottom:var(--spacing-3)}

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
.launch-slogan{position:absolute;inset-inline:10%;bottom:17%}
.launch-slogan p{color:var(--color-text-primary);font-size:40px;line-height:1.24;font-weight:400;letter-spacing:-.035em}
.launch-rule{display:block;width:36px;height:2px;background:#E0914D;margin-top:9px}
.login-or{width:100%;font-size:13px;color:var(--color-text-secondary)}.login-or .rule{flex:1}
.login-form{flex:1;min-width:0;padding:var(--spacing-8) var(--spacing-6);overflow-y:auto}
.welcome{width:100%;max-width:430px;margin-inline:auto;padding-top:15px}
.welcome h1{font-size:39px;letter-spacing:-.045em;line-height:1.13}
.welcome-slogan{display:none}
.welcome-mark{display:grid;place-items:center;width:64px;height:64px;border-radius:16px;background:#F8F7EF}.welcome-mark .impo-mark{width:24px;height:42px}
.welcome-art{height:170px;background:radial-gradient(ellipse at center,light-dark(#B9C8AC60,#4A614B80),transparent 68%)}.welcome-art img{height:150px;width:auto}.welcome-art img.chosen{width:150px;object-fit:cover;border-radius:28%;border:var(--impo-line) solid var(--impo-edge);box-sizing:border-box}
.onboarding{min-height:100dvh;padding:var(--spacing-8) var(--spacing-6);background:var(--color-background-body)}
@media(max-width:767px){
  .login-page{flex-direction:column}
  .launch-cover{display:none}
  .welcome-slogan{display:block;color:var(--color-text-secondary)}
  .login-form{padding:var(--spacing-6) var(--spacing-4)}
  .welcome h1{font-size:var(--impo-title-size)}
}
.dialog-body>*{flex-shrink:0}
.astryx-dialog-header{flex-shrink:0}.dialog-footer{flex-shrink:0;border-top:var(--impo-line) solid var(--color-border);background:var(--color-background-surface)}

.feed-filter>*{max-width:100%}.brief-masthead time{font-size:var(--impo-caption-size);line-height:1.5}
.moments-new{display:inline-flex;align-items:center;gap:var(--spacing-1);font-size:var(--impo-meta-size);font-weight:var(--font-weight-medium,500);color:var(--color-accent)}.moments-new-dot{width:8px;height:8px;border-radius:50%;background:var(--color-accent)}.moments-post{width:100%;min-width:0;padding-top:var(--spacing-6);border-top:var(--impo-line) solid var(--color-border)}
.moments-post-header{width:100%;min-width:0}.moments-post-header>.grow{min-width:0}.moments-post-header>.personal-agent-avatar{flex-shrink:0}
.brand-mark.moments-avatar{width:var(--spacing-10);height:var(--spacing-10);border-radius:28%;border:var(--impo-line) solid var(--impo-edge)}.brand-mark.moments-avatar .impo-mark{width:calc(var(--spacing-10) * .4);height:calc(var(--spacing-10) * .66)}
.moments-author{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-message-text-size);line-height:var(--impo-label-leading);font-weight:var(--font-weight-semibold)}
.moments-post-meta{display:flex;align-items:center;gap:var(--spacing-1);min-width:0;overflow:hidden;font-size:var(--impo-meta-size);line-height:var(--impo-label-leading)}.moments-origin{min-width:0;overflow:hidden;text-overflow:ellipsis}.moments-origin-icon{width:var(--spacing-3);height:var(--spacing-3);flex-shrink:0}.moments-post-meta time{flex-shrink:0}
.moments-card{width:100%;min-width:0}.moments-eyebrow{font-size:var(--impo-meta-size);line-height:var(--impo-label-leading);color:var(--color-text-secondary)}
.moments-title{font-family:var(--font-family-body);font-size:var(--impo-message-text-size);line-height:var(--impo-message-leading);font-weight:var(--font-weight-semibold);overflow-wrap:anywhere}.moments-card.is-done .moments-title{color:var(--color-text-secondary)}
.moments-media,.moments-picture{width:100%}
.moments-picture{min-width:0}
.moments-picture-button{display:flex;align-items:stretch;width:100%;height:auto;min-height:0;padding:0;border:0;border-radius:var(--radius-element);overflow:hidden;background-color:var(--color-background-muted);box-shadow:none}
.moments-picture-button>span>span{display:block;flex:1 1 auto;align-self:stretch;width:100%;min-width:0;overflow:hidden}
.moments-picture-image{display:block;width:100%;height:auto;max-width:none}.moments-picture-button.has-ratio .moments-picture-image{height:100%;object-fit:contain}
.moments-media:not([data-columns="1"]) .moments-picture-image{object-fit:cover}
.moments-picture-placeholder{width:100%;height:100%;color:var(--color-text-secondary)}
.moments-game{width:100%;min-width:0}.moments-game>.grow{min-width:0}.moments-game-cover{display:flex;align-items:center;justify-content:center;flex-shrink:0;width:calc(var(--spacing-6) * 3);height:calc(var(--spacing-6) * 3);border-radius:var(--radius-element);overflow:hidden;background:var(--color-background-muted);color:var(--color-text-secondary)}.moments-game-cover img{display:block;width:100%;height:100%;object-fit:cover}.moments-game .markdown{-webkit-user-select:text;user-select:text}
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
.tasks-page>section[aria-label]{background:var(--color-background-surface);border-radius:var(--radius-container);padding:var(--spacing-1) var(--spacing-2)}
.tasks-page .task-row .task-row-time,.tasks-page .trigger-section .row-detail{font-size:max(var(--font-size-base),var(--impo-caption-size));color:var(--color-text-secondary);font-variant-numeric:tabular-nums}
.task-row h3,.page h1,.dialog-body p,.connection-row .grow{overflow-wrap:anywhere}
.task-row h3{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.task-row .row-icon,.task-row .row-chevron,.task-row .status{flex-shrink:0}
.conversation-day{margin-top:var(--spacing-2)}.tasks-page .task-row{width:100%;min-height:48px;padding-block:var(--spacing-1)}.tasks-page .task-row .row-title{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;min-width:0;font-weight:var(--font-weight-regular,400)}.task-row-trigger{flex:none;color:var(--color-icon-secondary,var(--color-text-secondary))}.task-row-time{flex:none;white-space:nowrap}.task-status,.trigger-status{margin:0;padding:var(--spacing-3)}.trigger-section>.row{width:100%}.goal-row{width:100%;padding:var(--spacing-2) var(--spacing-1) var(--spacing-2) var(--spacing-3)}.goal-text{min-width:0;overflow-wrap:anywhere}.goal-row .astryx-button svg{width:17px;height:17px}.trigger-section-header{min-height:44px;padding-inline-start:var(--spacing-3)}.trigger-count{font-variant-numeric:tabular-nums;margin-inline-start:var(--spacing-1)}.trigger-section svg.flipped{transform:rotate(180deg)}.trigger-section svg.rotated{transform:rotate(90deg)}.trigger-fold-row,.trigger-paused-toggle{align-self:stretch;justify-content:flex-start}.trigger-fold-row{color:var(--color-text-accent)}.trigger-paused-toggle{color:var(--color-text-secondary)}.field-caption{font-weight:var(--font-weight-semibold,600)}
.page-heading>*,.filter-row>*{min-width:0}
small,.step,.notice,.suggestions button{font-size:var(--impo-caption-size)}
/* The two original logo shapes breathe independently inside a fixed layout box. */
.impo-mark{position:relative;display:block;width:0.6em;height:1em;overflow:visible;flex-shrink:0}
.impo-mark-body,.impo-mark-dot{position:absolute;inset:0;background:var(--impo-layer) center/contain no-repeat}
.impo-mark-body{--impo-layer:url("/app/assets/impo-mark-body.png")}
.impo-mark-dot{--impo-layer:url("/app/assets/impo-mark-dot.png")}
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
@media(max-width:767px){.astryx-app-shell-sidenav{display:none!important}.mobile-header{display:flex;border-bottom:var(--impo-line) solid var(--color-border);flex-shrink:0}.mobile-header .brand{font-size:var(--impo-brand-size)}.page{padding:var(--spacing-6) var(--spacing-4) var(--spacing-8)}.page h1{font-size:var(--impo-title-size)}.page-heading{align-items:start}.chat-page{height:auto}.empty{padding:var(--spacing-6) var(--spacing-3)}.empty h2{font-size:var(--impo-title-size)}.suggestions{flex-direction:column}.suggestions button{width:100%}.message.user{max-width:90%}.feed-card{padding:var(--spacing-5)}.feed-card h3{font-size:var(--impo-section-size)}.product-detail>img{height:14rem}.astryx-dialog{max-width:calc(100vw - var(--spacing-4))}}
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
.desktop-rewind{width:100%}.rewind-choices-label{font-family:var(--font-family-body);font-size:var(--impo-meta-size);line-height:1.5;letter-spacing:0;font-weight:600}
#astryx-app-shell-main{scroll-padding-top:var(--impo-toolbar-height)}
.rewind-overlay{position:fixed;inset:var(--spacing-3);z-index:52;pointer-events:none}
body:has(.impo-shell[data-wide-columns]:not([data-settings-column])) .rewind-overlay{inset-inline-start:calc(var(--impo-group-list-width) + var(--spacing-3))}
body:has(.impo-shell[data-full-page]:not([data-wide-columns])) .rewind-overlay[data-compact]{display:none}
.rewind-window{position:absolute;top:min(var(--impo-toolbar-height),20%);right:0;max-inline-size:100%;pointer-events:auto;background:var(--color-background-popover);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);box-shadow:var(--shadow-med)}
.rewind-clock{font-size:var(--impo-meta-size);color:var(--color-text-secondary);font-variant-numeric:tabular-nums}
.rewind-overlay[data-compact] .rewind-window{border-radius:var(--radius-full)}
.rewind-countdown{display:inline-flex;align-items:center;gap:var(--spacing-2);font-variant-numeric:tabular-nums;white-space:nowrap}
.rewind-record-dot{flex:none;width:8px;height:8px;border-radius:50%;background:var(--color-error)}
.rewind-pill-button,.group-list-rewind{flex:none}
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
.echo-transcript>.transcript-passage{margin:-8px -12px 7px;padding:8px 12px;border-radius:var(--radius-element);transition:background-color var(--duration-fast) var(--ease-standard)}
.echo-transcript>.transcript-passage[data-playable]{cursor:pointer}
@media(hover:hover){.echo-transcript>.transcript-passage[data-playable]:hover{background:var(--color-overlay-hover)}}
.echo-transcript>.transcript-passage[data-active]{background:var(--color-accent-muted)}
.rewind-player-dock{padding-top:var(--spacing-2)}
.rewind-player{width:100%;padding:var(--spacing-2) var(--spacing-4) var(--spacing-3);background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border-emphasized);border-radius:var(--impo-composer-radius);box-shadow:var(--shadow-low)}
.rewind-player-side{flex:1 1 0;min-width:0}
.rewind-player-clock{font-size:var(--impo-meta-size);font-variant-numeric:tabular-nums;line-height:1.35;white-space:nowrap}.rewind-player-clock small{color:var(--color-text-secondary)}
.rewind-player-rate{min-width:3.5rem;font-variant-numeric:tabular-nums}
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
.space-count,.session-count,.unread-count{display:inline-grid;place-items:center;flex-shrink:0;min-width:20px;height:20px;padding:0 6px;border-radius:10px;background:var(--impo-unread-red);color:#fff;font-size:12px;font-weight:600;line-height:1;font-variant-numeric:tabular-nums;vertical-align:middle}
.space-count[data-muted],.space-dot[data-muted]{background:var(--color-text-tertiary,var(--color-text-secondary))}
.space-row-muted{width:14px;height:14px;flex-shrink:0;color:var(--color-text-secondary)}
.boost-badge{display:inline-flex;align-items:center;gap:var(--spacing-1);flex-shrink:0;color:var(--color-text-secondary);font-size:var(--impo-meta-size);font-weight:var(--font-weight-medium,500);line-height:1.3}.boost-badge-icon{width:14px;height:14px;flex-shrink:0;color:var(--color-text-secondary)}.boost-badge[data-boosted] .boost-badge-icon{color:var(--color-accent)}.family-member-detail{display:inline-flex;align-items:center;justify-content:center;gap:var(--spacing-1);max-width:100%;min-width:0}.space-title-line{min-width:0;max-width:100%}.space-title-line>h1,.space-title-line>h3{min-width:0}.boost-list{list-style:none;margin:0;padding:0}.boost-list-row{display:flex;align-items:center;gap:var(--spacing-3);padding:var(--spacing-3) var(--spacing-4);min-height:56px}.boost-list-row+.boost-list-row{border-top:var(--impo-line) solid var(--color-border)}.boost-picture{--boost-edge-color:var(--boost-edge,var(--color-background-body));position:relative;display:inline-grid;place-items:center;flex:0 0 auto;border-radius:50%}.boost-picture[data-shape=rounded]{border-radius:calc(var(--boost-size)*.25)}.boost-picture[data-shape=capsule]{border-radius:var(--radius-full)}.boost-picture[data-boosted]{outline:2px solid var(--color-accent);outline-offset:1px}.boost-picture-badge{position:absolute;right:-4px;bottom:-4px;display:grid;place-items:center;width:clamp(12px,calc(var(--boost-size)*.4),20px);height:clamp(12px,calc(var(--boost-size)*.4),20px);border-radius:50%;background:var(--color-accent);color:var(--color-on-accent);box-shadow:0 0 0 1.5px var(--boost-edge-color)}.boost-picture-badge svg{width:62%;height:62%}.boost-picture-frame{display:inline-grid;place-items:center}.surface,.settings-group,.settings-list-group{--boost-edge:var(--color-background-card)}.command-palette,.astryx-dialog{--boost-edge:var(--color-background-popover)}.boost-picture[data-boosted][data-pop]{animation:boost-ring .6s ease-out}.boost-picture[data-pop] .boost-picture-badge{animation:boost-pop .6s cubic-bezier(.34,1.56,.64,1)}@keyframes boost-ring{from{outline-color:transparent;outline-offset:8px}}@keyframes boost-pop{from{transform:scale(0)}}@media (prefers-reduced-motion:reduce){.boost-picture[data-pop],.boost-picture[data-pop] .boost-picture-badge{animation:none}}.group-subtitle-line{min-width:0;max-width:100%}.group-subtitle-line>small{flex-shrink:0}.group-subtitle-line>small:first-child{flex:0 1 auto;min-width:0}.phone-group-title .group-subtitle-line{justify-content:center}.boost-header-state.boost-header-state{flex-shrink:0;width:var(--spacing-6);height:var(--spacing-6);min-height:0;min-width:0;padding:0;color:var(--color-text-secondary)}.boost-header-state[data-boosted].boost-header-state,.boost-header-state[data-boosted] *{color:var(--color-accent)}.usage-note{margin-top:var(--spacing-2);max-width:100%}.boost-pill.boost-pill{min-height:28px;padding-inline:var(--spacing-3);gap:var(--spacing-1);border-radius:var(--radius-full);border:var(--impo-line) solid var(--color-border-emphasized);background:transparent;color:var(--color-text-secondary)}.boost-pill.boost-pill svg{width:14px;height:14px}.boost-pill[data-boosted].boost-pill{border-color:transparent;background:var(--color-accent);color:var(--color-on-accent)}.boost-pill[data-boosted] *{color:var(--color-on-accent)}.group-event[data-group-event=boosted] span{display:inline-flex;align-items:center;gap:var(--spacing-1);color:var(--color-accent)}.group-event-icon{width:12px;height:12px;flex-shrink:0}.boost-lines{list-style:none;margin:0;padding:0}.boost-line-icon{width:18px;height:18px;flex-shrink:0;margin-top:1px;color:var(--color-icon-secondary)}.boost-inline-zap{display:inline;width:1em;height:1em;vertical-align:-.125em;color:var(--color-accent)}
.space-row-marker{color:var(--impo-unread-red)}
.space-dot,.unread-dot{display:inline-block;flex-shrink:0;width:8px;height:8px;border-radius:50%;background:var(--impo-unread-red);vertical-align:middle}
.row-title .session-count,.gadget-card h2 .session-count{margin-inline-start:var(--spacing-2)}
.button-mark,.dock-mark{position:relative;display:inline-flex;flex-shrink:0}
.button-mark>.sidebar-item-count{top:2px;right:0;pointer-events:none;box-shadow:0 0 0 2px var(--color-background-body)}
.sidebar-heading .button-mark>.sidebar-item-count{top:0;right:-2px;box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}
.mobile-header .button-mark>.sidebar-item-count{box-shadow:0 0 0 2px var(--color-background-surface)}
.dock-mark>.sidebar-item-count,.dock-mark>.sidebar-item-dot{pointer-events:none;box-shadow:none}
.sidebar-heading-end{display:flex;align-items:center;gap:4px;flex-shrink:0;margin-inline-start:auto}
.sidebar-heading[data-collapsed] .sidebar-heading-end{flex-direction:column;margin-inline-start:0}
.other-spaces-region{display:flex;align-items:center;flex-shrink:0}
.other-spaces.other-spaces{height:28px;min-height:28px;padding:0 6px}
.other-spaces-row{display:inline-flex;align-items:center;gap:6px}
.other-spaces-label{font-size:12px;color:var(--color-text-secondary);white-space:nowrap}
.spaces-page.spaces-page{position:relative;gap:var(--spacing-5);padding-block:max(var(--spacing-3),env(safe-area-inset-top)) var(--spacing-8)}
.spaces-notice-action{color:var(--color-text-accent);font-weight:var(--font-weight-semibold)}
.spaces-error{padding:var(--spacing-3)}
.spaces-empty{padding:var(--spacing-4)}
.group-list-header{flex:none;min-inline-size:0}
.spaces-titlebar{min-block-size:var(--impo-toolbar-height);padding-inline:var(--spacing-3);flex:none}
.spaces-titlebar>.astryx-stack-item,.spaces-title-actions{flex:1 1 0;min-inline-size:0}
.spaces-title-slot{flex:0 1 auto;min-inline-size:0;min-block-size:var(--impo-toolbar-height);max-inline-size:calc(100% - 104px)}
.spaces-product-name{margin:0;font-size:var(--impo-row-title-size);font-weight:var(--font-weight-semibold);line-height:var(--impo-label-leading);color:var(--color-text-primary);text-align:center;white-space:nowrap}
.spaces-header-tools{min-block-size:calc(var(--spacing-10) + var(--spacing-1));padding-inline:var(--spacing-3);padding-block:var(--spacing-1);flex:none}
.space-sync-status small{min-inline-size:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.space-sync-status{min-inline-size:0;max-inline-size:100%;overflow:hidden;color:var(--color-text-secondary)}
.wide-spaces-header{position:relative}
.spaces-row.spaces-row,.spaces-action.spaces-action{gap:var(--spacing-3)}
.spaces-row.spaces-row{min-height:64px}
.spaces-action.spaces-action{min-height:52px}
.group-invitation-dot.group-invitation-dot{flex:none;inline-size:calc(var(--spacing-2) + var(--spacing-1) / 2);block-size:calc(var(--spacing-2) + var(--spacing-1) / 2);border-radius:var(--radius-full);background:var(--impo-unread-red);box-shadow:0 0 0 calc(var(--spacing-1) / 2) var(--color-background-body);pointer-events:none}
.spaces-action.invitations-pending{position:sticky;inset-block-start:0;z-index:1;flex:none;background:color-mix(in srgb,var(--impo-unread-red) 8%,var(--color-background-body));border-radius:var(--radius-container);padding-block:var(--spacing-3)}
.invitations-pending .spaces-action-icon{position:relative}
.invitations-pending .group-invitation-dot{position:absolute;inset-block-start:calc(var(--spacing-1) / -2);inset-inline-end:var(--spacing-1)}
.invitations-pending .spaces-action-icon svg{box-sizing:content-box;padding:var(--spacing-2);border-radius:var(--radius-full);background:var(--impo-unread-red);color:var(--color-on-accent)}
.group-back{position:relative;flex-shrink:0}
.owner-switch-row>.group-invitation-dot{margin-inline:var(--spacing-2) var(--spacing-1)}
.group-back .group-invitation-dot{position:absolute;inset-block-start:0;inset-inline-end:0}
.button-mark>.group-invitation-dot{position:absolute;inset-block-start:calc(-1 * var(--spacing-1));inset-inline-end:calc(-1 * var(--spacing-1))}
.button-mark:has(>.group-invitation-dot)>.sidebar-item-count{inset-block-start:calc(-1 * var(--spacing-2));inset-inline-end:calc(-1 * var(--spacing-1))}
.button-mark>.sidebar-item-count+.group-invitation-dot{inset-block-start:auto;inset-block-end:calc(-1 * var(--spacing-1))}
.boost-picture[data-shape=rounded] .boost-picture-badge{width:clamp(var(--spacing-3),calc(var(--boost-size)*.28),var(--spacing-4));height:auto;aspect-ratio:1;right:0;bottom:0;translate:50% 50%}
.group-faces{overflow:hidden;border-radius:20%;background:var(--color-background-muted)}
.group-faces .person-face{border-radius:18%}
.spaces-row+.spaces-row::before,.spaces-action+.spaces-action::before{content:"";position:absolute;top:0;inset-inline-start:calc(var(--_item-inset-inline) + 48px + var(--spacing-3));inset-inline-end:var(--_item-inset-inline);border-top:var(--impo-line) solid var(--color-border);pointer-events:none}
.spaces-picture{display:inline-grid;place-items:center;flex:0 0 48px;width:48px;height:48px;color:var(--color-icon-secondary)}
.spaces-picture .personal-agent-avatar{width:48px;height:48px}
.spaces-picture-mark{display:inline-grid;place-items:center;width:48px;height:48px;background:var(--color-background-muted);color:var(--color-icon-secondary)}
.personal-mark.personal-mark{box-sizing:border-box;border-radius:28%;border:var(--impo-line) solid var(--impo-edge)}
.spaces-row-end{display:inline-flex;flex:none;align-items:center;gap:var(--spacing-2);margin-inline-start:auto}

.spaces-action-icon{display:inline-grid;place-items:center;width:48px;height:36px;color:var(--color-icon-secondary)}
.spaces-action-icon svg{width:22px;height:22px}
:root{--impo-group-list-width:320px}
.impo-shell[data-wide-columns]{--impo-sidebar-width:var(--impo-group-list-width)}
.impo-shell[data-wide-columns] .astryx-app-shell-sidenav{padding:0;transition:none}
.impo-shell[data-wide-columns] #astryx-app-shell-main{height:100%;margin:0;border-radius:0;min-width:0}
.wide-spaces{box-sizing:border-box;height:100%;width:100%;min-width:0;min-height:0;background:var(--color-background-body);border-inline-end:var(--impo-line) solid var(--color-border)}
.wide-space-rows{overflow-y:auto;overscroll-behavior:contain;min-height:0;scrollbar-width:thin}
.wide-space-rows>.spaces-row,.wide-space-rows>[data-space-row-menu]>.spaces-row{min-height:70px}
.wide-space-rows>.spaces-row:not([data-owner]){background:color-mix(in srgb,var(--color-accent-muted) 65%,transparent)}
.wide-space-rows>.spaces-row[aria-current=true],.wide-space-rows>[data-space-row-menu]>.spaces-row[aria-current=true]{background:var(--color-accent-muted)}
.wide-space-rows>.spaces-row:focus-visible,.wide-space-rows>[data-space-row-menu]>.spaces-row:focus-visible{box-shadow:inset 0 0 0 calc(var(--impo-line) * 2) var(--color-accent)}
.wide-space-rows>.spaces-row::before,.wide-space-rows>.spaces-action::before,.wide-space-rows>[data-space-row-menu]>.spaces-row::before{content:none}
.wide-space-list{flex:1 1 0;min-block-size:0;min-inline-size:0}
.wide-space-list>.wide-space-rows{flex:1 1 0}
.wide-space-list>.wide-space-pinned{flex:none;overflow:visible}
.wide-space-list>.star-strip{padding-inline:var(--spacing-3);padding-block-start:var(--spacing-1)}
.star-strip{flex:none;min-inline-size:0;min-block-size:84px}
.star-strip-divider{flex:none;inline-size:var(--impo-line);block-size:30px;margin:16px 3px 0 5px;background:var(--color-border)}
.star-strip-scroll{--star-start:#000;--star-end:#000;display:flex;flex:1 1 0;min-inline-size:0;padding-inline:3px;overflow-x:auto;overscroll-behavior-x:contain;scrollbar-width:none;-webkit-mask-image:linear-gradient(90deg,var(--star-start),#000 20px,#000 calc(100% - 28px),var(--star-end));mask-image:linear-gradient(90deg,var(--star-start),#000 20px,#000 calc(100% - 28px),var(--star-end))}
.star-strip-scroll::-webkit-scrollbar{display:none}
.star-strip-scroll[data-leading]{--star-start:transparent}
.star-strip-scroll[data-trailing]{--star-end:transparent}
.star-strip-scroll>*{flex:none}
.star-cell{box-sizing:border-box;flex:none;display:flex;flex-direction:column;align-items:center;gap:6px;inline-size:60px;min-block-size:84px;padding:6px 2px 0;border:0;border-radius:var(--radius-element);background:none;color:var(--color-text-primary);font:inherit}
button:is(.star-cell,.star-strip-empty,.star-pick,.home-dock-impo,.home-dock-bubble){cursor:pointer}
button:is(.star-cell,.star-strip-empty,.star-pick):hover{background:var(--color-overlay-hover)}
button:is(.star-cell,.star-strip-empty,.star-pick,.home-dock-impo,.home-dock-bubble):focus-visible{outline:none;box-shadow:inset 0 0 0 calc(var(--impo-line) * 2) var(--color-accent)}
.star-cell-face{position:relative;display:grid;place-items:center;flex:none;inline-size:50px;block-size:50px}
.star-cell-face .astryx-button{width:50px;height:50px;min-width:0;padding:0;border-radius:50%}
.star-cell-face>:is(.space-count,.space-dot,.rewind-record-dot),.home-dock-impo>:is(.space-count,.space-dot){position:absolute;inset-block-start:-4px;inset-inline-end:-5px;box-shadow:0 0 0 1.5px var(--color-background-body);pointer-events:none}
.star-cell-label{max-inline-size:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-meta-size);line-height:1.35}
.star-cell-label[data-dims]{color:var(--color-text-secondary)}
.star-cell-label b,.star-strip-empty b{font-weight:var(--font-weight-semibold)}
.star-face{box-sizing:border-box;display:inline-grid;place-items:center;flex:none;overflow:hidden;border-radius:50%;background:var(--color-background-muted);color:var(--color-icon-secondary)}
.star-face .group-faces{background:none}
.star-face-empty{border:1.5px dashed var(--color-text-tertiary,var(--color-text-secondary));background:none;color:var(--color-warning)}
.star-face-empty svg{width:20px;height:20px}
.star-strip-empty{flex:1 1 0;min-inline-size:0;display:flex;align-items:center;gap:var(--spacing-3);min-block-size:62px;padding:0 var(--spacing-2);border:0;border-radius:var(--radius-element);background:none;color:var(--color-text-primary);font:inherit;text-align:start}
.star-strip-empty :is(b,small){font-size:var(--font-size-base)}
.star-strip-empty small{font-size:var(--impo-meta-size);color:var(--color-text-secondary)}
.star-pick{display:flex;align-items:center;gap:var(--spacing-3);inline-size:100%;min-block-size:60px;padding:0 var(--spacing-2);border:0;border-radius:var(--radius-element);background:none;color:var(--color-text-primary);font:inherit;text-align:start}
.star-pick-name{flex:1;min-inline-size:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.star-pick-mark{flex:none;width:22px;height:22px;color:var(--color-icon-secondary)}
.star-pick[aria-pressed=true] .star-pick-mark{color:var(--color-warning);fill:currentColor}
.circle-heading{min-block-size:44px}
.circle-heading .circle-section{flex:none;padding-block:0}
.circle-heading .spaces-title-slot{flex:1 1 0;justify-content:flex-end;min-block-size:0;max-inline-size:none}
.spaces-page.spaces-page:has(~.home-dock){padding-block-end:calc(env(safe-area-inset-bottom) + 10rem)}
.home-dock{position:fixed;z-index:5;inset-inline:0;inset-block-end:0;box-sizing:border-box;padding:var(--spacing-8) max(var(--spacing-3),calc((100% - var(--impo-column-width)) / 2)) calc(env(safe-area-inset-bottom) + var(--spacing-3));background:linear-gradient(transparent,var(--color-background-body) var(--spacing-8));pointer-events:none}
.home-dock>*{pointer-events:auto}
.home-dock-impo{position:relative;flex:none;inline-size:52px;block-size:52px;padding:0;border:0;border-radius:50%;background:none}
.home-dock-impo .spaces-picture.personal-mark{width:52px;height:52px;border-radius:50%;object-fit:cover}
.home-dock-settings.home-dock-settings{flex:none;width:52px;height:52px;border:var(--impo-line) solid var(--color-border);border-radius:50%;background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur);box-shadow:var(--shadow-low)}
.home-ask{position:relative;flex:1 1 0;min-inline-size:0}
.home-ask-notice{margin-block-end:var(--spacing-2)}
.home-ask-draft{position:absolute;inset-block-start:3px;inset-inline-end:3px;width:9px;height:9px;border-radius:50%;background:var(--color-warning);pointer-events:none}
.home-dock-bubble{position:relative;align-self:flex-start;box-sizing:border-box;max-inline-size:min(100%,26rem);padding:9px 14px;border:var(--impo-line) solid var(--color-border);border-radius:18px;background:var(--color-background-surface);box-shadow:var(--shadow-med);color:var(--color-text-primary);font:inherit;font-size:var(--font-size-base);text-align:start}
.home-dock-bubble>span{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;overflow-wrap:anywhere}
.home-dock-bubble::after{content:"";position:absolute;inset-inline-start:20px;inset-block-end:-6px;width:11px;height:11px;border:solid var(--color-border);border-width:0 var(--impo-line) var(--impo-line) 0;background:inherit;transform:rotate(45deg)}
.space-row-lines{flex:1;min-inline-size:0;width:100%;text-align:start}
.space-row-title,.space-row-preview{min-inline-size:0}
.space-row-text{min-inline-size:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.space-row-title .space-row-text{flex:1}
.space-row-title small,.space-row-preview{font-size:var(--impo-meta-size);color:var(--color-text-secondary);font-weight:var(--font-weight-normal)}
.space-row-title small{flex:none}
.spaces-row-end .space-row-status{flex:0 1 auto;padding-inline:var(--spacing-2);border-radius:var(--radius-full);color:var(--color-text-secondary);background:var(--color-background-muted)}
.header-speaking.header-speaking{position:relative;color:var(--color-on-accent);background:var(--color-accent);border-radius:50%}
.header-speaking::after{content:"";position:absolute;inset:1px;border:1.5px solid var(--color-accent);border-radius:50%;pointer-events:none;animation:header-speaking 1.1s ease-in-out infinite alternate}
.saved-feedback{animation:saved-feedback 2s linear both}
@keyframes saved-feedback{0%,80%{opacity:1}100%{opacity:0}}
@keyframes header-speaking{from{transform:scale(.98);opacity:.9}to{transform:scale(1.12);opacity:.3}}
.speaking-face{position:relative;display:inline-flex;border-radius:50%}
.speaking-face[data-speaking]::after{content:"";position:absolute;inset:-2px;border:1.5px solid var(--color-accent);border-radius:50%;pointer-events:none;animation:header-speaking 1.1s ease-in-out infinite alternate}
.speaking-face-badge{position:absolute;inset-inline-end:-4px;inset-block-end:-4px;display:grid;place-items:center;width:19px;height:19px;border-radius:50%;background:var(--color-accent);color:var(--color-on-accent);border:1.5px solid var(--color-background-surface)}
.speaking-face-badge svg{width:11px;height:11px}
@media(prefers-reduced-motion:reduce){.header-speaking::after,.speaking-face::after,.saved-feedback{animation:none}}
.impo-shell[data-settings-column] .settings-layout{gap:0;padding:0}
.impo-shell[data-settings-column] .settings-index{box-sizing:border-box;width:var(--impo-group-list-width);padding:var(--spacing-4);border-inline-end:var(--impo-line) solid var(--color-border)}
.impo-shell[data-settings-column] .settings-detail{padding:var(--spacing-4)}
@media print{.impo-shell[data-wide-columns] .astryx-app-shell-sidenav{display:none!important}}
@media(max-width:767px){.impo-shell[data-full-page] .mobile-header,.mobile-dock[data-full-page],.mobile-dock-backdrop[data-full-page]{display:none!important}.impo-shell[data-full-page] #astryx-app-shell-main{padding-bottom:env(safe-area-inset-bottom)}}
/* The same switch at the leading edge of the sidebar's header and of the phone header outside Main Chat: the name gives
   way before the collapse button. The heading keeps its 44 px (32 + 12 below), so the rows under it never move. On the
   sidebar's shade the faces are ringed in that shade. Folded to icons it is the picture. */
.switch-start{flex:1 1 0;min-width:0;display:flex;align-items:center;justify-content:flex-start}
.sidebar-heading[data-switch]{height:44px;margin-bottom:0}
.sidebar-heading[data-switch][data-collapsed]{height:auto;margin-bottom:12px}
.sidebar-heading[data-collapsed] .switch-start{flex:none;justify-content:center}
.sidebar-heading[data-collapsed] .owner-switch.owner-switch{padding:0 4px}
.sidebar-heading .face-pile>.person-face{box-shadow:0 0 0 2px light-dark(#EAE7E0,#121614)}
.person-face{position:relative;display:inline-grid;place-items:center;flex:0 0 auto;border-radius:50%;overflow:hidden;background:var(--color-accent-muted);color:var(--color-text-primary);font-weight:var(--font-weight-medium,500);line-height:1}
:root{--impo-initials:light-dark(#D3E8D5,#2D4B3B)}
.person-face-initials{position:absolute;inset:0;display:grid;place-items:center;background:var(--impo-initials);color:var(--color-accent)}
.astryx-avatar:not(.personal-agent-avatar) .astryx-avatar-fallback{background:var(--impo-initials);color:var(--color-accent)}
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
.drive-upload-failed-line{color:var(--color-error)}
.astryx-button.apple-sign-in,.astryx-button.apple-sign-in:hover:not(:disabled){background:light-dark(#000,#fff);color:light-dark(#fff,#000);border-color:light-dark(#000,#fff)}
.family-member-grid{list-style:none;margin:0;padding:0;display:grid;grid-template-columns:repeat(auto-fill,minmax(76px,1fr));gap:var(--spacing-3) var(--spacing-2)}
.family-member-grid>li{display:flex;min-width:0}
.family-member-grid .family-member-cell{display:flex;justify-content:center;align-items:flex-start;width:100%;height:auto;min-height:0;padding:var(--spacing-1);border-radius:12px}
.family-member-cell-body{display:flex;flex-direction:column;align-items:center;gap:var(--spacing-1);width:100%;min-width:0;text-align:center}
.family-member-cell-title{max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-meta-size);color:var(--color-text-primary)}
.family-member-cell-title[data-wraps]{white-space:normal;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical}
.family-member-cell-body small{font-size:var(--impo-meta-size);color:var(--color-text-secondary)}
.family-member-control{display:grid;place-items:center;width:46px;height:46px;border-radius:50%;background:var(--color-background-muted);color:var(--color-text-primary)}
.family-member-control svg{width:20px;height:20px}
.family-member-grid>li[data-member-status=pending] .person-face{opacity:.55}
.family-member{min-height:44px}
.family-invite{display:flex;flex-direction:column;max-width:640px;gap:var(--spacing-4);border-radius:28px;padding:19px}
.family-join small{color:var(--color-text-secondary)}
.family-join [data-testid=join-paste]{flex-shrink:0}
.family-error{color:var(--color-text-red)}
.family-attention{color:var(--color-text-orange)}
.family-change-icon{display:inline-flex;flex:0 0 auto;color:var(--color-icon-accent)}
.game-message-card{--impo-touch-target:calc(var(--spacing-10) + var(--spacing-1));inline-size:calc(var(--spacing-10) * 8);max-inline-size:100%;box-sizing:border-box;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);color:var(--color-text-primary);box-shadow:var(--shadow-low)}
.game-cover{flex:none;inline-size:calc(var(--spacing-8) * 2);aspect-ratio:1;overflow:hidden;border-radius:var(--radius-container);background:var(--color-accent-muted);color:var(--color-accent)}
.game-cover img{inline-size:100%;block-size:100%;object-fit:cover}
.game-message-copy{min-width:0;overflow-wrap:anywhere;font-size:var(--impo-chat-text-size)}
.message:is(.user,.other) .game-message-copy .user-text{padding:0;background:none;color:var(--color-text-secondary);border-radius:0}
.game-message-card .game-cover{inline-size:calc(var(--spacing-6) * 2);border-radius:var(--radius-element)}
.game-message-card>p{margin:0;color:var(--color-text-secondary);font-size:max(var(--font-size-base),var(--impo-caption-size));line-height:1.45;overflow-wrap:anywhere}
.game-share{white-space:normal;overflow-wrap:anywhere;height:auto;min-block-size:calc(var(--spacing-10) + var(--spacing-1));max-inline-size:100%}
.game-result>h2{margin:0;text-align:center;font-size:var(--font-size-3xl);line-height:1.3;font-variant-numeric:tabular-nums}
.game-result>p{margin:0;text-align:center;overflow-wrap:anywhere}
.game-result-action{flex:1 1 auto;min-block-size:calc(var(--spacing-10) + var(--spacing-1))}
.mini-game-frame{width:100%;height:min(80dvh,calc(100dvh - var(--spacing-10) * 3));min-height:0;display:block;border:0;touch-action:none}
.group-invite-code{font-family:var(--font-family-code);font-size:var(--impo-title-size);color:var(--color-text-primary);user-select:all;overflow-wrap:anywhere}
.family-quiet-actions{align-items:flex-start;padding-top:var(--spacing-5)}
.model-maker{width:var(--spacing-6);height:var(--spacing-6);flex-shrink:0;background:currentColor;mask-size:contain;mask-position:center;mask-repeat:no-repeat}
.model-maker-dot{width:var(--spacing-2);height:var(--spacing-2);margin:var(--spacing-2);border-radius:var(--radius-full);background:var(--color-icon-secondary)}
.memory-panel[hidden]{display:none}
.settings-layout{flex:1;min-height:0;width:100%;padding:var(--spacing-6);overflow:hidden}
.settings-layout>.settings-index{width:var(--impo-settings-nav-width);flex-shrink:0;min-width:0;height:100%;overflow-y:auto;padding-bottom:var(--spacing-6)}
.settings-layout>.settings-detail{flex:1;min-width:0;height:100%;overflow-y:auto;padding:0 var(--spacing-2) var(--spacing-6)}
.settings-layout .settings-list-group{padding:var(--spacing-1)}
.settings-layout .settings-row,.settings-account-card{white-space:normal;text-align:start;min-width:0}
.settings-row[aria-current=page],.settings-account-card[aria-current=page]{background:var(--color-accent-muted)}
.pro-badge{display:inline-flex;align-items:center;padding:2px var(--spacing-2);border-radius:var(--radius-full);background:var(--color-accent);color:var(--color-on-accent);font-size:var(--impo-meta-size);font-weight:var(--font-weight-semibold);line-height:1.3}
.action-group{gap:var(--spacing-2)}.action-group:empty{display:none}.space-title-line{min-width:0}
.settings-signout.settings-signout{color:var(--color-text-red)}
.astryx-banner[data-status=info]{background:var(--color-background-muted)}.astryx-banner[data-status=info],.astryx-banner[data-status=info] *{color:inherit}
:is(.page,.settings-panel) .astryx-toggle-button[aria-pressed=false]{background:var(--color-background-muted)}
:is(.page,.settings-panel) .astryx-toggle-button[aria-pressed=true]{background:var(--color-accent);color:var(--color-on-accent)}
.settings-remove-photo{color:var(--color-text-danger,var(--impo-unread-red))}
.group-location-access{padding:var(--spacing-3)}.group-location-access-icon{width:22px;height:22px;flex:none;color:var(--impo-unread-red)}
.settings-check{width:20px;height:20px;flex:none;color:var(--color-accent)}
.settings-switch-row{padding-inline-start:var(--spacing-3);min-height:var(--impo-control-height)}.settings-switch-row>.row-icon{flex:none}
.settings-account-card .grow{overflow-wrap:anywhere}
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
.shared-links-list{list-style:none;margin:0;padding:0}
.shared-links-list>.shared-link{padding-block:var(--spacing-3)}
.shared-links-list>.shared-link+.shared-link{border-block-start:var(--impo-line) solid var(--color-border)}
.rewind-day>.row{width:100%}
.message.agent{margin-inline-end:var(--impo-reply-inset);padding:var(--spacing-4);padding-bottom:var(--spacing-1);background:var(--color-background-card);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-container);box-shadow:var(--shadow-low)}
@media(max-width:767px){.message.agent{padding-inline:12px;padding-block-start:14px;margin-inline-end:8px}}
.message.agent>.message-main{gap:var(--spacing-3)}
.message.agent:has(.markdown){background-color:var(--color-background-surface)}
.moments-post{padding:var(--spacing-4);background-color:var(--color-background-surface);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-container)}
.moments-post .moments-post-meta{font-size:max(var(--font-size-base),var(--impo-caption-size));color:var(--color-text-secondary)}
.rewind-reader .note-document,.rewind-reader .echo-transcript,.rewind-reader>.rewind-wait{background:var(--color-background-surface);border-radius:var(--radius-container);padding:var(--spacing-4);box-sizing:border-box;min-width:0}
.rewind-wait .loading{color:var(--color-text-primary);text-align:center;line-height:1.5}
/* Before a reply has words or files its body is empty: drop it so the gap above the activity line goes too, and pad the line's bottom to match the bubble's top. */
.message.agent .message-body:not(:has(>:not(.message-parts:empty))){display:none}
.message.agent>.message-main:has(.message-body:not(:has(>:not(.message-parts:empty))))>.reply-footer{padding-block-end:calc(var(--spacing-4) - var(--spacing-1))}
.mobile-agent-name,.top-bar-title[data-agent],.mobile-header .owner-switch,.top-bar .owner-switch{background:var(--impo-glass);border:var(--impo-line) solid var(--impo-edge);border-radius:var(--radius-full);box-shadow:var(--shadow-med);backdrop-filter:var(--impo-glass-blur)}
.top-bar-title[data-agent]{inset-inline:auto;left:50%;transform:translateX(-50%);top:var(--spacing-2);bottom:var(--spacing-2);max-width:50%;padding-inline:var(--spacing-4)}
.greeting-orb{width:calc(var(--spacing-10) * 3);height:calc(var(--spacing-10) * 3);object-fit:contain;align-self:flex-start}
.composer-quote{min-width:0;margin:var(--spacing-1);padding-inline-start:var(--spacing-3);border-inline-start:var(--spacing-1) solid var(--color-accent)}
.composer-quote-preview{min-width:0;overflow:hidden;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;font-size:var(--impo-caption-size);color:var(--color-text-secondary)}
.composer-quote-preview .markdown,.composer-quote-preview p{font-size:inherit;line-height:var(--impo-label-leading);margin:0}
.composer-quote-preview p{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.mobile-dock-backdrop{display:none}
@media(max-width:959px){
  [data-astryx-theme]{--impo-dock-height:calc(var(--spacing-12, 3rem) + var(--spacing-2))}
  .impo-shell[data-tab-dock] #astryx-app-shell-main{padding-bottom:calc(var(--impo-dock-height) + var(--spacing-4) + env(safe-area-inset-bottom))}
  .mobile-dock{display:flex;position:fixed;z-index:30;bottom:calc(var(--spacing-2) + env(safe-area-inset-bottom));inset-inline:0;width:min(500px,calc(100% - 2 * var(--spacing-3)));margin-inline:auto}
  .mobile-dock .wide-group-tab{min-height:var(--spacing-12, 3rem);overflow-wrap:anywhere;text-align:center}
  .mobile-dock .wide-tab-content>svg{height:28px}
  .mobile-dock-backdrop{display:block;position:fixed;z-index:29;pointer-events:none;inset:auto 0 0;height:calc(var(--impo-dock-height) + var(--spacing-10) + env(safe-area-inset-bottom));background-image:var(--impo-frosted-background);background-size:cover;background-position:center;background-attachment:fixed;mask-image:linear-gradient(transparent,black var(--impo-edge-fade))}
}
@media(max-width:767px){
  .mobile-header{position:relative;z-index:4}
  .mobile-agent-name{gap:var(--spacing-2);padding:var(--spacing-1) var(--spacing-3)}
  .mobile-header-trailing{gap:var(--spacing-2)}
}
@media(max-width:767px){
  body:has(.sticker-panel) .mobile-dock,body:has(.sticker-panel) .mobile-dock-backdrop{display:none}
  body:has(.sticker-panel) .impo-shell[data-tab-dock] #astryx-app-shell-main{padding-bottom:env(safe-area-inset-bottom)}
}
@media(prefers-reduced-transparency:reduce){
  [data-astryx-theme]{--color-background-card:var(--color-background-surface);--impo-glass:var(--color-background-surface);--impo-glass-blur:none;--impo-sidebar-frost:var(--impo-sidebar);--impo-sidebar-blur:none}
}
.avatar-crop-dialog.avatar-crop-dialog{background:var(--color-background-body);border:0;overscroll-behavior:contain}
.avatar-crop-layout.avatar-crop-layout{height:100%;min-height:0;padding-block-start:env(safe-area-inset-top)}
.avatar-crop-title{flex:none;margin:0;padding:var(--spacing-3) var(--spacing-4);text-align:center;font-size:var(--impo-nav-text-size);font-weight:var(--font-weight-semibold)}
.avatar-crop-stage.avatar-crop-stage{position:relative;display:grid;place-items:center;flex:1 1 0;min-height:0;overflow:hidden;container-type:size;touch-action:none;user-select:none;cursor:grab}
.avatar-crop-stage:active{cursor:grabbing}
.avatar-crop-stage:focus-visible{outline:1px solid var(--color-accent);outline-offset:-1px}
.avatar-crop-frame{position:relative;width:min(86cqw,88cqh,30rem);aspect-ratio:1;pointer-events:none}
.avatar-crop-frame img{position:absolute;max-width:none;max-height:none;image-orientation:from-image;background:white}
.avatar-crop-guide{position:absolute;inset:0;outline:1px solid var(--color-text-primary);box-shadow:0 0 0 150vmax color-mix(in srgb,var(--color-background-body) 75%,transparent)}
.avatar-crop-guide[data-group]::after{border-radius:25%}
.avatar-crop-guide::after{content:"";position:absolute;inset:0;border:1px solid var(--color-text-primary);border-radius:50%}
.avatar-crop-toolbar.avatar-crop-toolbar{flex:none;width:min(100%,32rem);align-self:center;padding:var(--spacing-3) max(var(--spacing-4),env(safe-area-inset-right)) max(var(--spacing-3),env(safe-area-inset-bottom)) max(var(--spacing-4),env(safe-area-inset-left))}
.avatar-crop-actions.avatar-crop-actions{justify-content:space-between;--impo-control-height:44px}
.avatar-crop-error{margin:0;color:var(--color-text-red);text-align:center}

.drive-content{position:relative;min-inline-size:0;min-block-size:var(--impo-control-height)}
.drive-drop-hint{margin:0;padding:var(--spacing-3);border:var(--impo-line) dashed var(--color-accent);border-radius:var(--radius-element);background:var(--color-accent-muted);color:var(--color-text-primary)}
.drive-list{list-style:none;margin:0;padding:0;min-inline-size:0}
.drive-list-row{min-inline-size:0;border-block-end:var(--impo-line) solid var(--color-border)}
.drive-list-row:last-child{border-block-end:0}
.drive-list-row[data-focused]{border-radius:var(--radius-element);background:var(--color-accent-muted)}
.drive-row-content{inline-size:100%;min-inline-size:0}
.drive-row-text{flex:1;min-inline-size:0;overflow-wrap:anywhere}
.drive-icon{flex:none;inline-size:var(--size-element-lg);block-size:var(--size-element-lg);overflow:hidden;border-radius:var(--radius-element);background:var(--color-background-muted);color:var(--color-icon-primary)}
.drive-icon img,.drive-icon video{inline-size:100%;block-size:100%;object-fit:cover}
.drive-icon{position:relative}
.drive-version{padding-block:var(--spacing-2);border-block-end:var(--impo-line) solid var(--color-border)}
.drive-version:last-child{border-block-end:0}
.drive-document{min-inline-size:0}
.drive-writing-status{padding-block-end:var(--spacing-2);margin-block-end:var(--spacing-3);border-block-end:var(--impo-line) solid var(--color-border)}
.drive-chat-file,.drive-change-line{min-inline-size:0;max-inline-size:100%}
.drive-change-line{padding-block:var(--spacing-1)}
.drive-change-line>.drive-reference-button{border-radius:var(--radius-full)}
.drive-reference-button{min-inline-size:0;max-inline-size:100%}
.drive-reference-label{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.drive-document-frame{inline-size:100%;block-size:min(65dvh,42rem);border:0;background:var(--color-background-surface)}
.drive-document-text{margin:0;max-inline-size:100%;white-space:pre-wrap;overflow-wrap:anywhere;font-family:inherit}
.drive-pdf-sheet{inline-size:100%;background:white}
.drive-pdf-page{display:block;inline-size:100%;block-size:100%;object-fit:contain}
.group-sticker-picture{display:inline-grid;place-items:center;flex-shrink:0;overflow:hidden}
.circle-scene-tile{--scene-top:#e3f2e5;--scene-bottom:#bfe0c8;position:relative;box-sizing:border-box;display:inline-grid;place-items:center;flex:none;overflow:hidden;background:linear-gradient(var(--scene-top),var(--scene-bottom));box-shadow:inset 0 0 0 var(--impo-line) var(--color-border)}
.circle-scene-tile[data-tone=orange]{--scene-top:#ffeeda;--scene-bottom:#fad0a4}
.circle-scene-tile[data-tone=blue]{--scene-top:#e2effc;--scene-bottom:#b7d4f4}
.circle-scene-tile[data-tone=purple]{--scene-top:#ece7fc;--scene-bottom:#cfc3f2}
.circle-scene-tile[data-tone=pink]{--scene-top:#fde8ef;--scene-bottom:#f3c1d4}
.circle-scene-tile[data-tone=yellow]{--scene-top:#fef4d5;--scene-bottom:#f5dc95}
.circle-scene-tile[data-tone=teal]{--scene-top:#dcf3ef;--scene-bottom:#a9dcd5}
.circle-scene-tile[data-tone=gray]{--scene-top:#eef1ee;--scene-bottom:#ccd5cf}
.circle-scene-tile::after{content:"";position:absolute;inset:0;background:light-dark(transparent,#0000001a);pointer-events:none}
.circle-scene-tile>img{display:block;width:84%;height:84%;object-fit:contain}
.circle-create{min-inline-size:0}
.circle-create-fields{display:flex;flex-direction:column;gap:var(--spacing-5);min-inline-size:0;margin:0;padding:0;border:0}
.settings-panel .circle-name-card.surface{max-width:none;padding:var(--spacing-4)}
.circle-name-card small{color:var(--color-text-secondary)}
.circle-name-card small[role=alert]{color:var(--color-error)}
.circle-name-card .circle-auto-name{flex:none;padding:1px var(--spacing-2);border-radius:var(--radius-full,999px);background:var(--color-accent-muted);color:var(--color-accent);font-weight:var(--font-weight-medium)}
.circle-scenes{gap:var(--spacing-5)}
.circle-scenes h3,.circle-scene-section{margin:0;color:var(--color-text-secondary);font-size:var(--font-size-base)!important;font-weight:var(--font-weight-semibold)}
.circle-scene-section{padding:var(--spacing-4) var(--spacing-2) var(--spacing-1)}
.circle-scene-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px}
:is(.circle-scene-card,.circle-scene-row,.circle-opener){box-sizing:border-box;border:0;color:var(--color-text-primary);font:inherit;text-align:start;cursor:pointer}
:is(.circle-scene-card,.circle-scene-row,.circle-opener):focus-visible{outline:none;box-shadow:inset 0 0 0 calc(var(--impo-line) * 2) var(--color-accent)}
:is(.circle-scene-card,.circle-scene-row,.circle-opener):disabled{cursor:default}
:is(.circle-scene-card,.circle-opener){border:var(--impo-line) solid var(--color-border);border-radius:18px;background:var(--color-background-surface)}
:is(.circle-scene-card,.circle-opener):hover:not(:disabled){background:linear-gradient(var(--color-overlay-hover),var(--color-overlay-hover)),var(--color-background-surface)}
.circle-scene-card{position:relative;display:flex;align-items:center;gap:var(--spacing-3);padding:var(--spacing-3)}
.circle-scene-grid .circle-scene-card{flex-direction:column;align-items:flex-start;gap:9px}
.circle-scene-card[aria-pressed=true]{border-color:var(--color-accent);background:var(--color-accent-muted);box-shadow:inset 0 0 0 var(--impo-line) var(--color-accent)}
.circle-scene-check{position:absolute;inset-block-start:11px;inset-inline-end:11px;box-sizing:border-box;width:24px;height:24px;padding:5px;border-radius:50%;background:var(--color-accent);color:var(--color-on-accent)}
.circle-scenes>.circle-scene-card>.circle-scene-check{inset-block-start:calc(50% - 12px)}
.circle-scenes>.circle-scene-card>.circle-scene-words{padding-inline-end:30px}
.circle-scene-words{display:flex;flex-direction:column;gap:3px;flex:1 1 auto;min-inline-size:0}
.circle-scene-words b{font-weight:var(--font-weight-semibold)}
.circle-scene-words small{color:var(--color-text-secondary);font-size:var(--impo-meta-size);line-height:1.4}
.circle-scene-row{display:flex;align-items:center;gap:var(--spacing-3);inline-size:100%;min-block-size:62px;padding:var(--spacing-2) 10px;border-radius:16px;background:none}
.circle-scene-row:hover:not(:disabled){background:var(--color-overlay-hover)}
.circle-scene-row[aria-current=true]{background:var(--color-accent-muted)}
.circle-scene-row>svg{flex:none;width:19px;height:19px;color:var(--color-accent)}
.circle-create-dock{position:sticky;z-index:2;inset-block-end:calc(env(safe-area-inset-bottom) + var(--spacing-3))}
.circle-create-bar{padding:var(--spacing-2) var(--spacing-2) var(--spacing-2) 10px;border:var(--impo-line) solid var(--color-border);border-radius:30px;background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur);box-shadow:var(--shadow-med)}
.circle-create-bar>b{min-inline-size:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-weight:var(--font-weight-semibold)}
.circle-create-bar>.astryx-button{flex:none}
.circle-opening{box-sizing:border-box;padding:var(--spacing-6) var(--spacing-3)}
.circle-welcome>*{flex:none}
.circle-welcome-mark{position:relative;align-self:flex-start;display:inline-flex;margin-block-end:var(--spacing-5)}
.circle-welcome-mark .spaces-picture.personal-mark{width:68px;height:68px;border-radius:50%;object-fit:cover}
.circle-welcome-mark .circle-scene-tile{position:absolute;inset-block-end:-9px;inset-inline-end:-19px;box-shadow:0 0 0 2.5px var(--color-background-surface)}
.circle-welcome p{margin:var(--spacing-2) 0 0}
.circle-welcome h3{margin:var(--spacing-5) 0 var(--spacing-2);color:var(--color-text-secondary);font-size:var(--font-size-base);font-weight:var(--font-weight-medium)}
.circle-opener{display:flex;align-items:center;gap:var(--spacing-3);inline-size:100%;min-block-size:56px;padding:10px 10px 10px var(--spacing-4)}
.circle-opener>span{flex:1;min-inline-size:0;font-weight:var(--font-weight-medium);overflow-wrap:anywhere}
.circle-opener>svg{box-sizing:border-box;flex:none;width:34px;height:34px;padding:9px;border-radius:50%;background:var(--color-accent-muted);color:var(--color-accent)}
.circle-opener:disabled{color:var(--color-text-secondary)}
.group-picture-color{inline-size:32px;block-size:32px;padding:0;border:0;border-radius:50%;cursor:pointer}
.group-picture-color[data-selected]{box-shadow:0 0 0 3px var(--color-background-surface),0 0 0 4.5px var(--color-accent)}
.group-picture-color:disabled{cursor:default;opacity:.6}
.group-picture-button{position:relative;display:inline-grid;place-items:center;padding:0;border:0;border-radius:14px;background:none;color:inherit;cursor:pointer}
.edit-badge{position:absolute;inset-inline-end:-5px;inset-block-end:-5px;display:grid;place-items:center;inline-size:24px;block-size:24px;border:var(--impo-line) solid var(--color-border);border-radius:50%;background:var(--color-background-popover);color:var(--color-icon-primary);pointer-events:none}
.edit-badge svg{inline-size:13px;block-size:13px}.group-picture-button[data-boosted]{margin:var(--spacing-2)}.group-picture-button[data-boosted] .edit-badge{inline-size:20px;block-size:20px;inset-inline-end:-16px;inset-block-start:-16px;inset-block-end:auto}.group-picture-button[data-boosted] .edit-badge svg{inline-size:11px;block-size:11px}
.edit-picture.edit-picture{inline-size:auto;block-size:auto;min-inline-size:0;min-block-size:0;padding:0;border-radius:var(--radius-full)}
.edit-picture-frame{position:relative;display:inline-grid;margin:6px}
.group-picture-button:disabled{cursor:default}
.forward-selection-header{position:sticky;top:0;z-index:3;flex-shrink:0;min-height:var(--impo-toolbar-height);padding:var(--spacing-2) var(--spacing-4);border-block-end:var(--impo-line) solid var(--color-border);background:var(--color-background-body)}
.forward-selection-count{font-size:15px;font-weight:550;text-align:center;margin-inline-end:var(--impo-control-height)}
.forward-selection-bar{padding:var(--spacing-3) var(--spacing-4)}
.forward-row{display:flex;align-items:center;gap:var(--spacing-2);min-inline-size:0;border-radius:14px}
.forward-row[data-selectable]{cursor:pointer}
.forward-row-content{flex:1 1 auto;min-inline-size:0}
.forward-check{display:grid;place-items:center;flex:none;inline-size:22px;block-size:22px;border:1.5px solid var(--color-border);border-radius:50%;color:#fff}
.forward-check[data-selected]{border-color:var(--color-accent);background:var(--color-accent)}
.forward-check[data-hidden]{visibility:hidden}
.forward-check svg{inline-size:14px;block-size:14px}
.forward-preview{padding:var(--spacing-3);border-radius:14px;background:var(--color-background-muted)}
.forward-preview-line{overflow-wrap:anywhere;display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:4;overflow:hidden}
.forward-preview-line[data-several]{-webkit-line-clamp:1}
@media print{[data-print-excluded],.page:has([data-print-selected-post])>.page-heading{display:none!important}.brief[data-print-selected-post]{break-after:auto}}
.circle-section{padding:var(--spacing-4) var(--spacing-2) var(--spacing-1);color:var(--color-text-secondary);font-size:var(--font-size-base);font-weight:var(--font-weight-medium);letter-spacing:0}
.circle-guide{box-sizing:border-box;width:100%;max-width:var(--impo-column-width);margin-inline:auto;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);text-align:center;background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur)}
.circle-guide h3{font-size:var(--font-size-xl);text-wrap:balance}
.circle-guide p{max-width:36ch;font-size:var(--font-size-base);color:var(--color-text-secondary);text-wrap:pretty}
.circle-guide .astryx-button{width:100%;min-height:var(--spacing-10);border-radius:var(--radius-full)}
.circle-guide-art img{width:var(--spacing-12);height:var(--spacing-12);object-fit:contain;border-radius:var(--radius-element)}
.circle-guide-art img:first-child{transform:rotate(-12deg) translateY(var(--spacing-1))}
.circle-guide-art img:last-child{transform:rotate(12deg) translateY(var(--spacing-1))}
.circle-guide-art .spaces-picture.personal-mark{flex:none;width:calc(3 * var(--spacing-6));height:calc(3 * var(--spacing-6));z-index:1;border-radius:50%;background:var(--color-background-surface);box-shadow:var(--shadow-low)}
.gadget-shop{flex:none;width:100%;max-width:var(--impo-column-width);margin-inline:auto}
.gadget-shop-card.gadget-shop-card{gap:var(--spacing-3);padding:var(--spacing-3);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-surface);box-shadow:var(--shadow-low)}
.gadget-shop-picture{display:block;flex:none;width:88px;height:88px;object-fit:cover;border-radius:var(--radius-element);background:var(--color-background-muted)}
.gadget-shop-words{display:flex;flex-direction:column;gap:3px}
.gadget-shop-words>span{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden}
.gadget-shop-words>b{color:var(--color-text-accent);font-size:var(--impo-row-title-size);font-weight:var(--font-weight-semibold)}
.gadget-shop-words>small{overflow:hidden;font-size:var(--impo-meta-size);text-overflow:ellipsis;white-space:nowrap}
.gadget-shop-open{flex:none;width:16px;height:16px;color:var(--color-icon-secondary)}
.circle-floating,.circle-details{flex:none;position:relative;z-index:6;box-sizing:border-box;width:100%}
.circle-floating,.circle-detail-heading{width:100%;display:grid;grid-template-columns:minmax(0,1fr) minmax(0,auto) minmax(0,1fr)}
.circle-floating{pointer-events:none;margin-block-end:calc(-1 * var(--spacing-3))}
.circle-floating~.chat-history-region{mask-image:linear-gradient(transparent,var(--color-text-primary) var(--spacing-6))}
.circle-floating~.chat-history-region .circle-history-inset{height:var(--spacing-3)}
.impo-shell:not([data-wide-columns]) .chat-page[data-conversation=main],.impo-shell:not([data-wide-columns]) .chat-page[data-conversation=main] :is(.chat-history-region,[data-virtuoso-scroller]){touch-action:pan-y pinch-zoom}
.swipe-back-blur{position:fixed;inset:0;z-index:900;pointer-events:none}
.swipe-back-blur>i{position:absolute;inset:0;-webkit-backdrop-filter:blur(calc(var(--swipe-back) * 6px));backdrop-filter:blur(calc(var(--swipe-back) * 6px));transition:backdrop-filter .08s linear,-webkit-backdrop-filter .08s linear}
.swipe-back-blur>i+i{-webkit-backdrop-filter:blur(calc(var(--swipe-back) * 20px));backdrop-filter:blur(calc(var(--swipe-back) * 20px));-webkit-mask-image:linear-gradient(90deg,#000,transparent);mask-image:linear-gradient(90deg,#000,transparent)}
@media print{.swipe-back-blur{display:none}}
.circle-side{position:relative;z-index:1;min-width:0}
.circle-side .astryx-button,.circle-subtitle,.circle-name,.circle-tabs{border:var(--impo-line) solid var(--color-border);background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur);box-shadow:var(--shadow-low);border-radius:var(--radius-full)}
.circle-side .astryx-button{pointer-events:auto;flex:none;width:calc(var(--spacing-10) + var(--spacing-1));height:calc(var(--spacing-10) + var(--spacing-1));padding:0}
.circle-side .astryx-button svg.lucide,.circle-tabs .astryx-button svg.lucide{width:var(--spacing-5);height:var(--spacing-5)}
.circle-side .astryx-button:hover,.circle-tabs .astryx-button:hover{background:var(--color-background-muted)}
.circle-back{position:relative;flex:none}
.circle-back :is(.space-count,.space-dot,.group-invitation-dot){position:absolute;inset-block-start:0;inset-inline-end:calc(-1 * var(--spacing-1));pointer-events:none}
.circle-identity{min-width:0;max-width:min(var(--impo-column-width),50vw)}
.circle-identity .circle-open.circle-open{display:flex;align-items:center;justify-content:center;pointer-events:auto;width:fit-content;max-width:100%;height:auto;min-height:0;overflow:visible;padding:0;border:0;background:transparent;box-shadow:none}
.circle-open>*{max-width:100%;min-width:0}
.circle-stack{max-width:100%;min-width:0;padding-block-start:var(--spacing-1)}
.circle-face,.circle-detail-picture{flex:none;position:relative;box-sizing:border-box;width:calc(3 * var(--spacing-6));height:calc(3 * var(--spacing-6));border-radius:50%;background:var(--color-background-surface);box-shadow:0 0 0 var(--spacing-1) var(--impo-glass),var(--shadow-med)}
.circle-detail-picture{width:calc(2 * var(--spacing-7));height:calc(2 * var(--spacing-7));box-shadow:var(--shadow-low)}
:is(.circle-face,.circle-detail-picture)[data-boosted]{box-shadow:0 0 0 calc(2 * var(--impo-line)) var(--color-accent),var(--shadow-med)}
.network-boost-host{width:100%;max-width:var(--impo-column-width)}
.network-boost.settings-group{padding:var(--spacing-3)}
.network-boost.settings-group[data-short]{padding:var(--spacing-1) var(--spacing-2)}
.network-boost .network-boost-open{flex:1;min-width:0;height:auto;min-height:var(--spacing-10);padding:0 var(--spacing-1);justify-content:flex-start;text-align:start;white-space:normal}
.network-boost-open>*{min-width:0;max-width:100%}
.network-boost-mark{flex:none;display:grid;place-items:center;width:var(--spacing-8);height:var(--spacing-8);border-radius:50%;background:var(--color-background-muted);color:var(--color-text-accent)}
.network-boost-mark svg{width:var(--spacing-4);height:var(--spacing-4)}
.network-boost-mark[data-boosted]{background:var(--color-accent);color:var(--color-on-accent)}
.network-boost[data-short] .network-boost-mark{width:var(--spacing-6);height:var(--spacing-6)}
.network-boost[data-spent] b{color:var(--color-warning)}
:is(.circle-face,.circle-detail-picture) :is(.spaces-picture.personal-mark,.personal-agent-avatar){flex:none;width:100%;height:100%;border-radius:50%;object-fit:cover;overflow:hidden}
.circle-presence{position:absolute;inset-inline-end:0;inset-block-end:var(--spacing-1);padding:var(--spacing-1);border-radius:50%;background:var(--color-background-surface);box-shadow:var(--shadow-low)}
.circle-name{position:relative;margin-block-start:calc(-1 * var(--spacing-2));padding:var(--spacing-1) var(--spacing-3);max-width:100%;min-width:0;min-height:var(--spacing-8);font-size:var(--font-size-lg)}
.circle-name b,.circle-detail-heading h1,.circle-detail-heading small{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.circle-name b{font-weight:var(--font-weight-medium)}
.circle-name .boost-badge{min-width:0;max-width:65%}
.circle-name .boost-badge>span{overflow:hidden;text-overflow:ellipsis}
.circle-open:hover .circle-name{background:var(--color-background-surface);box-shadow:var(--shadow-med)}
.circle-subtitle{pointer-events:auto;max-width:100%;padding-inline:var(--spacing-2);font-size:var(--impo-meta-size)}
.circle-details{position:sticky;inset-block-start:0;border-block-end:var(--impo-line) solid var(--color-border);background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur)}
.circle-detail-heading h1{font-size:var(--impo-section-size)}
.circle-detail-heading .space-title-line,.circle-detail-heading .circle-identity>*{min-width:0;max-width:100%}
.circle-tabs{max-width:100%;overflow-x:auto;scrollbar-width:none;overscroll-behavior-x:contain}
.circle-tabs .circle-tab.circle-tab{position:relative;flex:1 0 auto;min-width:var(--spacing-10);width:clamp(var(--spacing-10),11vw,calc(2 * var(--spacing-7)));height:calc(var(--spacing-10) + var(--spacing-1));padding:0;border-radius:var(--radius-full);color:var(--color-text-secondary)}
.circle-tabs .circle-tab[aria-current=page]{background:var(--color-accent-muted);color:var(--color-text-accent);box-shadow:var(--shadow-low)}
.circle-tabs .circle-tab[data-attention]::after{content:"";position:absolute;top:var(--spacing-1);inset-inline-end:var(--spacing-2);width:var(--spacing-2);height:var(--spacing-2);border-radius:50%;background:var(--color-accent)}
.circle-tabs .circle-tab :is(img,.rewind-mark,.spaces-picture.personal-mark){flex:none;width:var(--spacing-6);height:var(--spacing-6);border-radius:var(--radius-inner);object-fit:contain}
@media (max-height:34rem){
  .circle-stack,.circle-detail-heading .circle-identity{flex-direction:row;gap:var(--spacing-2)}
  .circle-face,.circle-detail-picture{width:var(--spacing-10);height:var(--spacing-10)}
  .circle-name{margin-block-start:0}
  .circle-presence{inset-block-end:0;padding:var(--impo-line)}
  .circle-detail-heading .circle-identity>:last-child{display:none}
}
@media (max-width:28rem){
  .circle-floating:has(.header-speaking) .circle-side:last-child{flex-direction:column-reverse;align-items:flex-end}
  .circle-identity{max-width:58vw}
  .circle-name{padding-inline:var(--spacing-2)}
}
@media print{.circle-floating,.circle-details{display:none!important}}
.circle-game-list{padding:0;list-style:none}
.circle-game+.circle-game{border-block-start:var(--impo-line) solid var(--color-border)}
.circle-game-copy{flex:1 1 12ch;min-width:0;overflow-wrap:anywhere}
.circle-game .astryx-button{min-height:var(--spacing-10);margin-inline-start:auto;border-radius:var(--radius-full)}
.circle-games-empty{text-align:center}
.circle-games-empty img{width:calc(3 * var(--spacing-6));height:calc(3 * var(--spacing-6));border-radius:var(--radius-container)}
.circle-games-empty p{max-width:36ch;color:var(--color-text-secondary)}
`;
