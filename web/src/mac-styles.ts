import { wideLayoutQuery } from "./AppSidebar";

const mac = "html[data-desktop=mac]";
const interactive = ":is(button,a,input,textarea,select,label,summary,iframe,[role=button],[role=link],[role=tab],[role=checkbox],[role=switch],[role=radio],[role=option],[role=menuitem],[role=combobox],[role=searchbox],[role=slider],[contenteditable],[tabindex]:not([tabindex='-1']))";
const chrome = ":is(.group-list-header,.wide-spaces-header,.circle-floating,.circle-detail-heading,.top-bar,.mac-drag-strip)";
const frosted = "background-color:var(--color-background-body);background-image:var(--impo-frosted-background);background-size:cover;background-position:center;background-attachment:fixed";

const desktop = (root: string) => `
${root}{--impo-titlebar:52px}
${root},${root} [data-astryx-theme]{
--font-size-sm:.6875rem;--font-size-base:.8125rem;--font-size-lg:.9375rem;--font-size-xl:1.0625rem;--font-size-2xl:1.25rem;--font-size-3xl:1.5rem;--font-size-4xl:1.875rem;--font-size-5xl:2.25rem;
--size-element-sm:24px;--size-element-md:28px;--size-element-lg:32px;
--radius-element:8px;--radius-container:14px;
--impo-control-height:28px;--impo-small-control-height:24px;--impo-toolbar-height:var(--impo-titlebar);--impo-chat-header-height:var(--impo-titlebar);--impo-mobile-header-height:var(--impo-titlebar);
--impo-nav-row-height:28px;--impo-nav-text-size:13px;--impo-nav-leading:18px;--impo-nav-icon-size:16px;--impo-nav-radius:6px;
--impo-sidebar-page-height:30px;--impo-sidebar-page-size:13px;--impo-sidebar-page-icon:16px;--impo-sidebar-task-height:26px;--impo-sidebar-task-size:13px;
--impo-brand-size:15px;--impo-label-leading:18px;--impo-toolbar-leading:16px;--impo-avatar-small-size:22px;--impo-look-choice-size:2.75rem;--impo-theme-choice-height:52px;
--impo-row-title-size:13px;--impo-caption-size:12px;--impo-meta-size:11px;--impo-eyebrow-size:10px;
--impo-title-size:22px;--impo-section-size:17px;--impo-page-title-size:24px;--impo-settings-title-size:20px;--impo-settings-heading-size:13px;--impo-settings-icon-size:16px;--impo-settings-width:720px;--impo-form-control-width:420px;
--impo-message-text-size:14px;--impo-message-leading:20px;--impo-chat-text-size:var(--font-size-lg);--impo-chat-leading:var(--spacing-6);--impo-chat-reply-leading:1.55;--impo-message-action-size:calc(var(--spacing-8) + var(--spacing-1));--impo-message-radius:16px;--impo-prose-leading:1.6;
--impo-composer-radius:16px;--impo-composer-editor-height:var(--impo-message-action-size);--impo-composer-button-size:var(--impo-message-action-size);--impo-composer-mark-size:26px;--impo-composer-icon-size:var(--spacing-5);--impo-composer-leading:var(--impo-chat-leading);--impo-composer-hold-size:13px;--impo-composer-mode-size:12px;
--impo-loader-size:36px;--impo-edge-fade:16px;--impo-chat-fade:18px
}

${root} .summon-mark-badge{inset-inline-end:-2px;inset-block-end:-2px;width:12px;height:12px}
${root} .wide-spaces{border-inline-end:var(--impo-line) solid color-mix(in srgb,var(--color-border) 70%,transparent)}
${root} .wide-spaces-header{padding:0}
${root} .spaces-titlebar{height:var(--impo-titlebar);flex:none;padding-inline:var(--spacing-3)}
${root} .wide-spaces-header .astryx-button svg.lucide{width:16px;height:16px}
${root} .wide-space-rows{padding-inline:8px;gap:1px}
${root} .spaces-row.spaces-row{min-height:52px;gap:10px}
${root} .wide-space-rows>.spaces-row{min-height:56px;border-radius:8px}
${root} .wide-space-rows>.spaces-row:not([data-owner]):not([aria-current=true]){background:transparent}
${root} .spaces-picture{flex:0 0 40px;width:40px;height:40px}
${root} :is(.spaces-picture .personal-agent-avatar,.spaces-picture-mark){width:40px;height:40px}
${root} .spaces-action.spaces-action{min-height:40px}
${root} .spaces-action-icon{width:40px;height:28px}
${root} .spaces-action-icon svg{width:18px;height:18px}
${root} .space-row-title{font-size:13px;font-weight:600}

${root} .top-bar .astryx-button svg.lucide{width:var(--spacing-4);height:var(--spacing-4)}
${root} .top-bar{padding:0 16px}
${root} :is(.top-bar-title h1,.top-bar-title b){font-size:13px;font-weight:600}
${root} .top-bar-spacer{width:28px;height:28px}

${root} .page{padding:20px 28px 28px;gap:16px}
${root} .page-heading{margin:0 0 4px}
${root} :is(.page,.settings-panel,.dialog-body){font-size:var(--font-size-base)}
:where(${root}) :where(.page,.settings-panel,.dialog-body) :where(strong,b){font-weight:600}
:where(${root}) :where(.impo-text-button:is([data-variant=primary],[data-variant=secondary],[data-variant=ghost],[data-variant=destructive]):not(.fills-width,:is(.login-page,.onboarding,.welcome,.shared-reply,.game-message-card) *)){width:fit-content}
${root} .action-group{flex-direction:row;flex-wrap:wrap;align-items:center}
${root} :is(.page,.settings-panel) :is(.astryx-text-input,.astryx-selector){max-width:var(--impo-form-control-width)}
${root} :is(.page,.settings-panel) .astryx-segmented-control{max-width:var(--impo-form-control-width)}
${root} :is(.gadget-card,.family-invite,.settings-panel .surface){max-width:none}
${root} .settings-layout .settings-panel{margin-inline:auto}
${root} .network-boost-host{max-width:calc(var(--impo-column-width) - 56px)}
${root} .language-choices .astryx-list{display:grid;grid-template-columns:repeat(auto-fill,minmax(180px,1fr))}
${root} .gadget-chat-bar{padding-inline:28px}
${root} .settings-switch-row{padding-inline-end:12px}
${root} .settings-switch-row label{color:var(--color-text-primary);font-weight:var(--font-weight-normal)}
${root} h3{font-size:15px}
${root} .lede{font-size:13px}
${root} .empty h2{font-size:20px}
${root} .empty>.impo-mark{width:18px;height:30px}
${root} .row{min-height:40px;padding:8px 10px}
${root} .settings-list-group>.row{padding:8px 12px}
${root} .settings-panel h3{font-size:15px}
${root} .markdown h1{font-size:18px}
${root} :is(.markdown h2,.markdown h3){font-size:15px}
${root} .markdown :is(h4,h5,h6){font-size:13px}
${root} .message.agent{padding:12px 14px 4px}
${root} :is(.message.user,.message.other) .user-text{padding:6px 12px}
${root} .message.user .user-text{border-radius:17px 17px 4px 17px}
${root} .message.other .user-text{border-radius:17px;border-start-start-radius:4px}
${root} :is(.gadget-card h2,.note-section-heading,.device-request-title,.rewind-confirm h3){font-size:17px}
${root} :is(.gadget-confirmation h2,.confirmation h1,.confirmation h2,.shared-reply-title){font-size:20px}
${root} :is(.transcript-passage>p,.note-paragraph,.chapter-chip){font-size:var(--font-size-lg)}
${root} :is(.live-caption,.command-input){font-size:15px}
${root} .choice-chips .astryx-button{font-size:13px}
${root} .welcome h1{font-size:30px}
${root} .chip{line-height:1.6}
`;

export const desktopStyles = `${desktop(mac)}
@media ${wideLayoutQuery}{${desktop(`html:not([data-desktop=mac])`)}}`;

export const macStyles = `
${mac}{--mac-lights:80px}
${mac}[data-full-screen]{--mac-lights:0px}

${mac},${mac} body,${mac} #root{background:transparent}
${mac} body{-webkit-user-select:none;user-select:none}
${mac} :is(input,textarea,[contenteditable],[contenteditable] *,.user-text,.markdown,.message-body,code,pre,.detail,.mono,.prototype,.transcript-passage,.note-document,.note-paragraph,.drive-document,.drive-document-text,.moments-card .markdown,.feed-card p,.mobile-download-url,.facts dd,.excerpt){-webkit-user-select:text;user-select:text}
${mac} :is(button,label,summary,select,[role=button],[role=tab],[role=checkbox],[role=switch],[role=radio],[role=option],[role=menuitem],[role=menuitemradio],[role=menuitemcheckbox],[role=slider],.astryx-button,.row,.country-row,.phone-field-country,.command-option,.outgoing-failed-mark,.echo-transcript>.transcript-passage[data-playable]){cursor:default}
${mac} :is(button,[role=button],[role=tab],[role=menuitem],.astryx-button) *{cursor:inherit}
${mac} a[href]:not(.astryx-button):not(.row):not([role]){cursor:pointer}
${mac} :is(img,svg,a):not([draggable=true]){-webkit-user-drag:none}
${mac} :is(.markdown,.user-text,.message-body) :is(img,a){-webkit-user-drag:auto}
${mac} *{scrollbar-color:auto}
${mac} :is(.wide-space-rows,.composer-attachment-row){scrollbar-width:auto}

${mac} .mac-drag-strip{position:fixed;inset:0 0 auto 0;height:var(--impo-titlebar);z-index:0;-webkit-app-region:drag;pointer-events:none}
${mac} body:has(.impo-shell:not([data-full-page])) .mac-drag-strip{display:none}
${mac} ${chrome}{-webkit-app-region:drag}
${mac} ${chrome} ${interactive},${mac} body:not(:has(.impo-shell:not([data-full-page]))) ${interactive}{-webkit-app-region:no-drag}
${mac} :is(dialog,[role=dialog],[role=alertdialog],[role=menu],[role=listbox],[role=tooltip],[popover]){-webkit-app-region:no-drag}
${mac} :is(.login-page,.onboarding,.launch-cover,.app-opening,.shared-reply){padding-top:var(--impo-titlebar)}

${mac} .impo-shell.impo-shell{background:transparent}
${mac} .impo-shell .astryx-app-shell-sidenav{background:transparent;box-shadow:none}
${mac} .impo-shell #astryx-app-shell-main{margin:0;border-radius:0}
${mac} .wide-spaces{background:transparent}
${mac} .spaces-titlebar>.astryx-stack-item,${mac} .spaces-title-actions{min-inline-size:var(--mac-lights)}
${mac} .wide-space-rows{--color-overlay-hover:transparent;--impo-nav-hover:transparent}
${mac} .star-cell-face .astryx-button{border:var(--impo-line) solid var(--impo-edge);background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur);box-shadow:var(--shadow-low)}
${mac} .star-cell-face .astryx-button svg.lucide{width:20px;height:20px}
${mac} .impo-shell[data-settings-column] #astryx-app-shell-main{background:transparent}
${mac} .impo-shell[data-settings-column] .settings-layout{position:relative}
${mac} .impo-shell[data-settings-column] .settings-layout::before{content:"";position:absolute;inset:0 0 auto 0;height:var(--impo-titlebar);z-index:0;-webkit-app-region:drag;pointer-events:none}
${mac} .impo-shell[data-settings-column] .settings-layout ${interactive}{-webkit-app-region:no-drag}
${mac} .impo-shell[data-settings-column] .settings-index{padding:var(--impo-titlebar) 12px 12px;--color-overlay-hover:transparent;border-inline-end:var(--impo-line) solid color-mix(in srgb,var(--color-border) 70%,transparent)}
${mac} .impo-shell[data-settings-column] .settings-detail{padding:var(--impo-titlebar) 24px 24px;${frosted}}
${mac} .impo-shell[data-full-page] #astryx-app-shell-main{padding-top:var(--impo-titlebar)}
${mac} .impo-shell:not([data-wide-columns]) :is(.top-bar.top-bar,.circle-floating,.circle-detail-heading){padding-inline-start:max(16px,var(--mac-lights))}

${mac} .sidebar-overlay.sidebar-overlay{inset:0 auto 0 0;width:min(var(--impo-group-list-width),100vw);padding-top:var(--impo-titlebar);border-inline-end:var(--impo-line) solid var(--color-border);box-shadow:0 10px 40px light-dark(#0000002e,#00000080);--impo-sidebar-page-height:30px;--impo-sidebar-page-size:13px;--impo-sidebar-page-icon:16px;--impo-sidebar-page-frame:20px;--impo-sidebar-task-height:26px;--impo-sidebar-task-size:13px;--color-overlay-hover:transparent;--impo-nav-hover:transparent}
${mac} .sidebar-overlay.sidebar-overlay::backdrop{background:light-dark(#0000001a,#0000004d)}
${mac} .sidebar-overlay .sidebar-more-list{--impo-sidebar-page-height:30px;--impo-sidebar-page-size:13px;--impo-sidebar-page-icon:16px;--impo-sidebar-page-frame:20px}
${mac} .sidebar-overlay .sidebar-more-title{font-size:13px}

${mac} :is(.row,.settings-list-group,.drive-list,.timeline,.sidebar-scroll){--color-overlay-hover:transparent;--impo-nav-hover:transparent}
${mac} .row:hover{background:transparent}
`;
