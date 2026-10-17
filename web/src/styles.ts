// Product composition and rich-content styles share the Astryx theme tokens.
// Keep fallback focus styles in the reset layer. Unlayered rules override
// Astryx's component layers, including the outline reset on inner editors.
export const styles = `
@layer reset {
  :where(:focus-visible){outline:var(--impo-focus-width) solid var(--color-accent);outline-offset:var(--impo-focus-offset)}
}
@layer reset {
*{box-sizing:border-box}html,body,#root{height:100%;margin:0}body{background:var(--color-background-body);color:var(--color-text-primary);font-family:var(--font-family-body)}button,a,input,select,textarea{-webkit-tap-highlight-color:transparent}button{cursor:pointer}a:where(:not(.astryx-button)){color:var(--color-text-accent);text-underline-offset:.2em}p,h1,h2,h3,ul{margin:0}h1,h2,h3{font-family:var(--font-family-heading);font-weight:var(--font-weight-medium)}h1{font-size:var(--impo-title-size);line-height:1.13;letter-spacing:-.035em}h2{font-size:var(--impo-section-size);line-height:1.22;letter-spacing:-.025em}h3{font-size:19px;line-height:1.3;letter-spacing:-.015em}p{line-height:1.55}small{font-size:.8rem;color:var(--color-text-secondary);line-height:1.5}svg{width:1.2em;height:1.2em;flex-shrink:0}img{max-width:100%}
}
.grow{flex:1;min-width:0}.muted{color:var(--color-text-secondary)}.eyebrow{font-size:var(--impo-eyebrow-size);line-height:1.5;text-transform:uppercase;letter-spacing:.115em;font-weight:600;color:var(--color-text-secondary)}.lede{max-width:65ch;color:var(--color-text-secondary);font-size:16px;line-height:1.55}
/* Sidebar geometry follows the live Manus rail; Astryx owns navigation states. */
.sidebar{width:100%;height:100%;min-height:0;overflow:hidden;gap:30px}
.sidebar-heading{flex-shrink:0;padding-inline:var(--spacing-1)}
.brand{display:flex;align-items:center;gap:var(--spacing-2);font-family:var(--font-family-heading);font-size:var(--impo-brand-size);font-weight:var(--font-weight-medium);letter-spacing:0;text-decoration:none;line-height:var(--spacing-6)}
.brand-mark{display:grid;place-items:center;width:30px;height:30px;flex-shrink:0;border-radius:25%;background:#F8F7EF}.brand .brand-mark .impo-mark{width:14px;height:22px}
.nav-links{overflow-y:auto;min-height:0;gap:30px}.nav-eyebrow{padding:0 var(--spacing-3) var(--spacing-1)}
.rewind-mark{display:block;flex-shrink:0;object-fit:contain}.astryx-button img.rewind-mark{width:28px;height:28px;max-width:none}
.navigation-icon{width:var(--impo-nav-icon-size);height:var(--impo-nav-icon-size);color:var(--impo-navigation-icon,var(--color-icon-secondary))}
.sidebar-bottom{margin-top:auto;flex-shrink:0}.sidebar-bottom>.astryx-button{font-size:var(--impo-nav-text-size)}
.top-bar{position:sticky;top:0;z-index:3;background:var(--color-background-body);height:var(--impo-toolbar-height);min-height:var(--impo-toolbar-height);flex-shrink:0;padding:var(--spacing-3) 28px;border-bottom:var(--impo-line) solid var(--color-border)}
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
.detail{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;overflow-wrap:anywhere;color:var(--color-text-secondary);font-size:var(--impo-meta-size)}.mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;overflow-wrap:anywhere}.muted{color:var(--color-text-secondary)}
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
.gadget-confirmation{width:100%;max-width:470px;align-self:center;margin-top:40px;padding:26px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);border-radius:28px;box-shadow:var(--shadow-med,var(--shadow-low))}.gadget-confirmation h2{font-size:27px;overflow-wrap:anywhere}.gadget-confirmation p{line-height:1.7}.gadget-confirmation-icon{width:32px;height:32px;color:var(--color-icon-primary)}
@media(max-width:767px){.gadget-chat-bar{padding:var(--spacing-3) var(--spacing-4) 0}.gadget-tile{width:80px;height:80px}.gadget-confirmation{margin-top:var(--spacing-4)}}
/* Generated components use the same host theme; native A2UI styles are not injected. */
.generated-card{min-width:0;width:100%;padding:var(--spacing-5);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-surface);box-shadow:var(--shadow-low);overflow:hidden}
.generated-card h3{overflow-wrap:anywhere}.generated-summary{font-size:var(--impo-caption-size);color:var(--color-text-secondary);overflow-wrap:anywhere}
.generated-viewport{overflow:auto;min-width:0;scrollbar-gutter:stable;overscroll-behavior:contain;padding:var(--spacing-1)}
.generated-viewport:focus-visible{outline:var(--spacing-1) solid var(--color-accent);outline-offset:calc(-1 * var(--spacing-1))}
.generated-column,.generated-row{min-width:0;width:100%}.generated-row>*{min-width:0;max-width:100%;flex:1 1 auto}
.generated-text{white-space:pre-wrap;overflow-wrap:anywhere;min-width:0}.generated-text-h1,.generated-text-h2,.generated-text-h3{font-family:var(--font-family-heading);font-size:var(--font-size-xl);line-height:var(--impo-heading-leading)}
.generated-text-h4,.generated-text-h5{font-weight:var(--font-weight-medium)}.generated-text-caption{font-size:var(--impo-caption-size);color:var(--color-text-secondary)}
.generated-card .astryx-button{white-space:normal;height:auto;min-height:var(--impo-control-height);overflow-wrap:anywhere;max-width:100%;flex-shrink:0}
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
/* Study chat: a 640px reading column, 22px between items, the composer in a 686px column. */
.top-bar-title .agent-mark,.top-bar-title .personal-agent-avatar{width:24px;height:24px}
.chat-welcome{width:100%;max-width:calc(var(--impo-reading-width) + 80px);margin-inline:auto;padding:54px 40px 30px;overflow-y:auto}.chat-welcome .row{min-height:44px}
.brand-mark.chat-welcome-mark{width:54px;height:54px;border-radius:25%}.brand-mark.chat-welcome-mark .impo-mark{width:24px;height:40px}
.code-heading .copy-button,.attachment>.astryx-button{min-width:28px;min-height:28px;height:28px}.code-heading .copy-button{width:28px;padding:0}
.file-card-icon{width:32px;height:32px;color:var(--color-icon-primary)}.file-card h3{font-size:19px;overflow-wrap:anywhere}
.brand-mark.agent-mark{width:24px;height:24px;border-radius:25%}.brand-mark.agent-mark .impo-mark{width:11px;height:18px}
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
.message.user .message-body{background:var(--color-background-muted);border-radius:21px 21px 5px 21px;padding:13px 17px}
.user-text{white-space:pre-wrap;overflow-wrap:anywhere;font-size:14px;line-height:1.55;user-select:text}
.message.agent>.message-main{gap:22px}
.message-identity{min-height:24px;color:var(--color-text-primary)}
.message-identity b{font-size:12px;line-height:1.5;font-weight:600;overflow-wrap:anywhere}
.message-author{font-size:var(--impo-caption-size);font-weight:var(--font-weight-medium);color:var(--color-text-secondary);line-height:var(--impo-message-byline-height)}
.message-actions{min-height:var(--impo-control-height);color:var(--color-text-secondary);transition:opacity var(--duration-fast) ease-out}
.message-actions time{font-size:var(--impo-meta-size);color:var(--color-text-secondary)}
.copy-action{min-width:0;max-width:100%}
.copy-button{flex-shrink:0}
.copy-button svg{width:var(--spacing-4);height:var(--spacing-4)}
.copy-error{font-size:var(--impo-caption-size);overflow-wrap:anywhere}
.visually-hidden{position:absolute;width:var(--impo-line);height:var(--impo-line);padding:0;margin:calc(-1 * var(--impo-line));overflow:hidden;clip-path:inset(50%);white-space:nowrap;border:0}
.message-parts:empty{display:none}
.message-status{color:var(--color-accent);font-size:12px;font-weight:500}.message-status small{font-size:12px;font-weight:500;color:inherit}
.status-dot{display:block;width:6px;height:6px;border-radius:50%;flex-shrink:0;background:currentColor}.status-dot.pulse{animation:pulse 1.4s ease-in-out infinite}
.message-status.attention{color:var(--impo-status)}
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
.code-block{min-width:0;max-width:100%;overflow:hidden;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);background:var(--color-background-surface)}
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
.markdown hr{border:0;border-top:var(--impo-line) solid var(--color-border);margin-block:var(--spacing-7)}
.katex-display{max-width:100%;overflow-x:auto;overflow-y:hidden}
.composer-region{min-width:0;background:var(--color-background-body)}
.composer-mode{padding-inline:var(--spacing-1);font-size:12px;color:var(--color-text-secondary)}
.composer-icon{width:var(--impo-composer-icon-size);height:var(--impo-composer-icon-size)}
.composer-attach-icon{width:calc(var(--impo-composer-icon-size) + var(--impo-line));height:calc(var(--impo-composer-icon-size) + var(--impo-line))}
@media(min-width:768px) and (hover:hover) and (pointer:fine){
  .message-actions,.message-actions .copy-button{min-height:var(--impo-message-action-size)}
  .message-actions .copy-button{min-width:var(--impo-message-action-size);width:var(--impo-message-action-size);height:var(--impo-message-action-size);padding:0}
  .message.user .message-actions,.message.agent .message-time{opacity:0;pointer-events:none}
  .message.user{position:relative}.message.user .message-actions{position:absolute;inset-inline-end:100%;bottom:0;padding-inline-end:var(--spacing-2);white-space:nowrap}
  .message:hover .message-actions,.message:focus-within .message-actions,.message .message-actions:has([data-copy-state=copied], [data-copy-state=error]){opacity:1;pointer-events:auto}
  .message:hover .message-time,.message:focus-within .message-time{opacity:1;pointer-events:auto}
}
.attachment{font-size:.8rem;border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-element);padding:var(--spacing-1) var(--spacing-2);max-width:100%}.attachment small{min-width:0;max-width:30ch;overflow:hidden;text-overflow:ellipsis}.attachment>.astryx-button{flex-shrink:0}.step{font-size:.8rem;color:var(--color-text-secondary)}.products{overflow-x:auto;padding-bottom:var(--spacing-3);align-items:stretch}.product{width:12rem;min-width:12rem;height:auto;text-align:left;padding:var(--spacing-2);white-space:normal}.product>span{width:100%}.product img{height:11rem;width:100%;object-fit:contain;background:var(--color-background-surface)}.product small,.product strong,.product p{margin-inline:var(--spacing-3)}.product strong{font-size:.9rem;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.product p{margin-top:auto;font-weight:600}.product-placeholder{min-height:9rem;display:grid;place-content:center}.product-detail{flex:1;min-height:0;overflow-y:auto}.product-detail>img{flex-shrink:0;height:20rem;object-fit:contain;align-self:center}.product-description{white-space:pre-wrap}.product-footer{flex-shrink:0;background:var(--color-background-surface);border-top:var(--impo-line) solid var(--color-border)}.product-footer a{color:var(--color-on-accent)}.brief+.brief{padding-top:var(--spacing-3)}.brief-summary{font-size:16px;line-height:1.55}.feed-card p{line-height:1.55}.feed-bullets{padding-left:var(--spacing-5);list-style:disc;display:flex;flex-direction:column;gap:var(--spacing-1)}.feed-sources{margin-inline-start:calc(var(--spacing-2) * -1)}.feed-card.lead-card{background:var(--color-accent-muted)}.feed-card h3{font-family:var(--font-family-heading);font-size:var(--impo-section-size);font-weight:var(--font-weight-medium);line-height:1.35}.feed-card ul{padding-left:var(--spacing-5);line-height:1.7}.connection-row{min-height:60px;padding:var(--spacing-3);border-radius:var(--radius-element)}.connection-row:hover{background:var(--color-overlay-hover)}.connection-icon{display:grid;place-items:center;width:32px;height:32px;flex-shrink:0;border-radius:10px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border);padding:5px;color:var(--color-icon-secondary)}.connection-icon svg{width:18px;height:18px}.connection-status.connected{color:var(--color-text-accent)}.connection-icon img{width:100%;height:100%;object-fit:contain}.avatar-choice{width:3.5rem;height:3.5rem;border-radius:50%;overflow:hidden;padding:var(--spacing-1)}.avatar-choice.selected{box-shadow:inset 0 0 0 var(--impo-focus-width) var(--color-accent)}.avatar-choice img{display:block;width:3rem;height:3rem;object-fit:contain}.utterance{padding:var(--spacing-4);background:var(--color-background-muted);border-radius:var(--radius-element)}.legal{font-size:12px;line-height:1.5;color:var(--color-text-secondary)}.cl-cardBox{box-shadow:none!important}.cl-card{background:var(--color-background-surface)!important}.fixture-banner{text-align:center;background:var(--impo-peach);font-size:.7rem}.mobile-header,.mobile-dock,.mobile-menu{display:none}.tabs{border-bottom:var(--impo-line) solid var(--color-border);padding-bottom:var(--spacing-3)}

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
.launch-wordmark{font-family:var(--font-family-heading);font-size:76px;line-height:1;font-weight:450;letter-spacing:-.065em}
.launch-slogan{position:absolute;left:10%;bottom:17%}
.launch-slogan p{color:var(--color-text-primary);font-size:40px;line-height:1.24;font-weight:400;letter-spacing:-.035em}
.launch-rule{display:block;width:36px;height:2px;background:#E0914D;margin-top:9px}
.login-form{flex:1;min-width:0;padding:var(--spacing-8) var(--spacing-6);overflow-y:auto}
.welcome{width:100%;max-width:430px;margin-inline:auto;padding-top:15px}
.welcome h1{font-size:39px;letter-spacing:-.045em;line-height:1.13}
.welcome-mark{display:grid;place-items:center;width:64px;height:64px;border-radius:16px;background:#F8F7EF}.welcome-mark .impo-mark{width:24px;height:42px}
.welcome-art{height:170px;background:radial-gradient(ellipse at center,light-dark(#B9C8AC60,#4A614B80),transparent 68%)}.welcome-art img{height:150px;width:auto}
.onboarding{min-height:100dvh;padding:var(--spacing-8) var(--spacing-6);background:var(--color-background-body)}
@media(max-width:767px){
  .login-page{flex-direction:column}
  .launch-cover{display:none}
  .login-form{padding:var(--spacing-6) var(--spacing-4)}
  .welcome h1{font-size:var(--impo-title-size)}
}
.dialog-body>*{flex-shrink:0}
.astryx-dialog-header{flex-shrink:0}.dialog-footer{flex-shrink:0;border-top:var(--impo-line) solid var(--color-border);background:var(--color-background-surface)}
.personal-agent-avatar{flex-shrink:0;background:var(--color-background-surface)}.personal-agent-avatar img{object-fit:contain}.message-author p{line-height:1.5;overflow-wrap:anywhere}
.composer-tools{min-width:0}.composer-tools>small{min-width:0;overflow-wrap:anywhere}.composer-tools>.astryx-button{flex-shrink:0}
.feed-filter>*{max-width:100%}.brief-masthead time{font-size:var(--impo-caption-size);line-height:1.5}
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
.brand{color:var(--color-text-primary)}.brand .impo-mark,.message-identity .impo-mark,.message-identity .personal-agent-avatar{height:var(--spacing-6);width:var(--spacing-6)}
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
small,.eyebrow,.message-author,.legal,.notice{font-size:var(--impo-caption-size)}
.filter-row>:first-child{flex-basis:100%}
.avatar-choice{width:calc(var(--spacing-6) * 2);height:calc(var(--spacing-6) * 2)}

}
@media(max-width:767px){
  .chat-page[data-conversation=main]>.top-bar{display:none}
  .mobile-agent-name{display:flex;align-items:center;gap:var(--spacing-3);min-width:0;text-decoration:none;color:var(--color-text-primary)}
  .mobile-agent-name b{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:var(--impo-message-text-size);font-weight:var(--font-weight-semibold)}
  .chat-composer-dock{padding:var(--spacing-2) var(--spacing-4) var(--spacing-3)}
}
@media(max-width:359px){.avatar-options{display:grid;grid-template-columns:repeat(3,calc(var(--spacing-6) * 2))}.page-heading h1{font-size:var(--impo-title-size)}}
@media(prefers-reduced-motion:reduce){*,*::before,*::after{animation:none!important;scroll-behavior:auto!important;transition:none!important}}
@media print{.sidebar,.mobile-header,.mobile-dock,.no-print,.page-heading button,.fixture-banner{display:none!important}.astryx-app-shell,#astryx-app-shell-main{height:auto!important;overflow:visible!important}#astryx-app-shell-main{display:flex;flex-direction:column}.fixture-banner{flex-shrink:0}.page{flex-shrink:0;max-width:none;padding:0}.feed-card{break-inside:avoid}.brief{break-after:page}body{background:white}}
.note-list{margin:0;padding-left:21px;list-style:disc;display:flex;flex-direction:column;gap:var(--spacing-2)}.note-list ul{list-style:circle}.note-list ul{margin:var(--spacing-1) 0 0;padding-left:var(--impo-prose-list-indent,26px);display:flex;flex-direction:column;gap:var(--spacing-1)}.note-list li{line-height:var(--line-height-relaxed)}.note-list li::marker{color:var(--color-text-secondary)}.note-highlights{padding:16px;background:var(--color-background-muted);border-radius:14px}.note-highlights .note-list{padding-left:18px}.note-highlights .note-list{gap:var(--spacing-2)}.note-cites{display:inline;white-space:nowrap;margin-left:.15em}.note-cite{display:inline-flex;align-items:center;justify-content:center;min-width:28px;height:28px;padding:0 6px;margin:-6px 0;border:0;border-radius:8px;background:transparent;color:var(--color-accent);font:inherit;font-size:11px;line-height:1;vertical-align:middle;cursor:pointer}.note-cite:hover,.note-cite[aria-expanded=true]{background:var(--color-accent-muted)}.note-cite:focus-visible{outline:2px solid var(--color-accent);outline-offset:1px}.note-source{margin:var(--spacing-3) 0 var(--spacing-1)}.note-source-number{font-size:11px;color:var(--color-accent);font-variant-numeric:tabular-nums}.note-source-text{white-space:pre-wrap;line-height:1.65}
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
.speaker-sample{margin:0;line-height:1.55}
.note-composer-dock{position:sticky;bottom:0;z-index:2;flex-shrink:0;margin-top:auto;width:100%;max-width:750px;align-self:center;padding:10px 32px 24px;background:var(--color-background-body)}
.note-composer{padding:10px;background:var(--color-background-surface);border:var(--impo-line) solid var(--color-border-emphasized);border-radius:var(--impo-composer-radius)}.note-composer>:first-child{flex:1;min-width:0}
/* Rewind library: day eyebrows above book rows; the summary stays a muted second line. */
.rewind-library .eyebrow{padding-top:var(--spacing-3)}.rewind-day{gap:0}.rewind-row-summary{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.desktop-rewind{width:100%}.rewind-choices-label{font-size:var(--impo-meta-size);font-weight:600}
/* The live Rewind strip: a dark capsule above the page with the original mark, elapsed time and pixel history. */
.rewind-strip{position:sticky;top:0;z-index:4;flex-shrink:0;padding:10px 28px 0;background:var(--color-background-body)}
/* Scrolled-to and focused content stays clear of the sticky top bar (and the live Rewind strip). */
#astryx-app-shell-main{scroll-padding-top:var(--impo-toolbar-height)}#astryx-app-shell-main:has(>.rewind-strip){scroll-padding-top:calc(86px + var(--impo-toolbar-height))}
#astryx-app-shell-main:has(>.rewind-strip) .top-bar{top:86px}
.rewind-banner{min-height:76px;padding:10px 12px;border-radius:16px;background:#1A1A1A;color:#F5F5F5;overflow:hidden}
.rewind-banner-open{display:flex;flex:1;min-width:0;align-items:center;justify-content:center;gap:var(--spacing-3);padding:0;border:0;border-radius:8px;background:transparent;color:inherit;font:inherit;text-align:left;cursor:pointer}
.rewind-banner .rewind-mark{border-radius:50%;background:#FAF5E9}
.rewind-banner-copy{display:flex;flex-direction:column;gap:var(--spacing-1);min-width:64px;max-width:160px}
.rewind-title{font-size:18px;font-weight:500;line-height:1.15}.rewind-clock{font-size:11px;line-height:1.3;font-variant-numeric:tabular-nums;opacity:.78;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.pixel-wave{width:120px;min-width:35px;height:54px}
/* Rewind confirmation: only the final action carries solid destructive colour. */
.rewind-confirm{--color-error-muted:light-dark(#A13D32,#F4ABA0);--color-error:light-dark(#FFF8F6,#371A16);padding:26px;border-radius:28px;box-shadow:var(--shadow-med)}.rewind-confirm h3{font-size:23px;line-height:1.22}.rewind-confirm-icon{width:32px;height:32px;color:var(--color-icon-primary)}
.rewind-voice{padding:var(--spacing-4) var(--spacing-5)}.rewind-voice p{line-height:1.55}
.rewind-banner-stop{--color-background-muted:#F5F5F5;--color-text-primary:#264D3D;--color-icon-primary:#264D3D;flex-shrink:0}
@media(max-width:767px){.rewind-strip{padding-inline:var(--spacing-4)}.note-composer-dock{padding:var(--spacing-2) var(--spacing-4) var(--spacing-3)}}
`;
