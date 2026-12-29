// The Location page, the Family's Photos page and the trail and photo cards in replies. One stylesheet, hoisted
// and shared by every component that renders it (React keeps a single copy per `href`).
const css = `
.family-gadget-city-pin{padding:10px;border-radius:50%;border:1px dashed var(--color-border);background:var(--color-background-surface);color:var(--color-icon-secondary)}
.family-location-page,.family-photos-page{flex:1;min-height:0}
.family-location-page{height:100%}
.family-location{position:relative;isolation:isolate;flex:1;min-height:0;overflow:hidden;
  --home-sheet-peek:clamp(148px,28%,200px);--home-sheet-max:calc(100% - 126px);--home-sheet-detent:var(--home-sheet-peek);
  --home-sheet-height:min(var(--home-sheet-max),max(min(var(--home-sheet-peek),var(--home-sheet-max)),var(--home-sheet-drag-height,var(--home-sheet-detent))));
  --home-sheet-width:min(100%,40rem);--home-sheet-motion:block-size .22s ease-out,bottom .22s ease-out}
.family-location[data-height=half]{--home-sheet-detent:57%}
.family-location[data-height=full]{--home-sheet-detent:var(--home-sheet-max)}
.family-location[style*="--home-sheet-drag-height"]{--home-sheet-motion:none}
.family-location-map{position:absolute;inset:0;z-index:0}
.family-location .family-map-overlay{top:64px}
.family-location .maplibregl-ctrl-top-right{top:64px}
.family-location .maplibregl-ctrl-bottom-right{bottom:var(--home-sheet-height);transition:var(--home-sheet-motion)}
.family-home-top{position:absolute;inset:0 0 auto;z-index:2;pointer-events:none}
.family-home-top .top-bar{background:transparent;border:0}
.family-home-top .top-bar::after{display:none}
.family-home-top .astryx-button,.family-home-top .top-bar-heading{pointer-events:auto;border-radius:var(--radius-element);background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur);box-shadow:var(--shadow-low)}
.family-home-top .top-bar-heading{padding:var(--spacing-1) var(--spacing-4)}
.family-home-map-actions{position:absolute;inset-inline:0;bottom:var(--home-sheet-height);margin-inline:auto;width:var(--home-sheet-width);box-sizing:border-box;padding:0 var(--spacing-3) var(--spacing-3);z-index:1;pointer-events:none;transition:var(--home-sheet-motion)}
.family-home-map-button.family-home-map-button{pointer-events:auto;border-radius:var(--radius-element);background:var(--impo-glass);backdrop-filter:var(--impo-glass-blur);box-shadow:var(--shadow-low)}
.family-home-locate{margin-inline-start:auto;margin-inline-end:var(--spacing-7)}
.family-home-panel{position:absolute;inset:auto 0 0;margin-inline:auto;z-index:3;width:var(--home-sheet-width);block-size:var(--home-sheet-height);transition:var(--home-sheet-motion);overflow:hidden;border:var(--impo-line) solid var(--color-border);border-block-end:0;border-radius:24px 24px 0 0;background:var(--color-background-surface);box-shadow:var(--shadow-med)}
.family-home-grip-row{flex:none;height:30px}
.family-home-grip.family-home-grip{width:76px;min-height:28px;height:28px;touch-action:none;cursor:ns-resize;color:var(--color-icon-secondary)}
.family-home-grip-bar{display:block;width:36px;height:4px;border-radius:2px;background:currentColor;opacity:.45}
.family-home-content{min-height:0;flex:1}
.family-home-heading{padding:0 var(--spacing-4) var(--spacing-2);flex:none}
.family-home-heading h1{font-size:20px;line-height:1.2;margin:0;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.family-home-day-heading .family-row{min-width:0;flex:1}
.family-home-chips{min-width:0;width:100%}
.family-home-chips .family-home-chip{flex:1 1 0;min-width:0;min-height:calc(var(--spacing-6) * 2);height:auto;padding:var(--spacing-1);border-radius:var(--radius-container)}
.home-section-label{white-space:normal;overflow-wrap:anywhere;line-height:1.2;font-size:var(--font-size-base)}
.home-section-label strong{font-weight:var(--font-weight-medium)}
.home-section-label svg{width:var(--spacing-5);height:var(--spacing-5)}
.family-home-capsule b{font-size:17px;font-weight:var(--font-weight-semibold);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:50vw}
.family-home-top .family-home-capsule{min-height:44px;padding-inline:var(--spacing-2) var(--spacing-4);border-radius:22px}
.family-home-close{flex:none;border-radius:999px}
.family-home-empty{text-align:center;padding-block:var(--spacing-2)}
.family-home-empty small{color:var(--color-text-secondary)}
.family-home-empty-icon{display:grid;place-items:center;width:64px;height:64px;margin-bottom:var(--spacing-1);border-radius:50%;background:var(--color-accent-muted);color:var(--color-accent)}
.family-home-empty-icon svg{width:28px;height:28px}
.family-stop{display:flex;gap:var(--spacing-3);align-items:stretch;width:100%;padding:0;border:0;background:transparent;color:inherit;font:inherit;text-align:start;cursor:pointer}
.family-stop-rail{position:relative;flex:none;width:12px}
.family-stop-rail::before,.family-stop-rail::after{content:"";position:absolute;inset-inline-start:5px;width:2px;background:color-mix(in srgb,var(--tone) 35%,transparent)}
.family-stop-rail::before{top:0;height:6px}
.family-stop-rail::after{top:18px;bottom:0}
.family-stop[data-first] .family-stop-rail::before,.family-stop[data-last] .family-stop-rail::after{display:none}
.family-stop-dot{position:absolute;top:6px;inset-inline-start:0;width:12px;height:12px;box-sizing:border-box;border:2.5px solid var(--tone);border-radius:50%;background:var(--color-background-surface)}
.family-stop[data-first] .family-stop-dot{background:var(--tone)}
.family-stop-text{display:flex;flex-direction:column;gap:2px;min-width:0;padding-bottom:var(--spacing-3)}
.family-stop[data-last] .family-stop-text{padding-bottom:0}
.family-stop-text small{color:var(--color-text-secondary)}
.family-location-list{position:relative;flex:1;min-height:0;overflow-y:auto;overscroll-behavior-y:contain;padding:var(--spacing-1) var(--spacing-4) var(--spacing-6)}
.family-home-section{flex:none;padding-block-end:var(--spacing-4)}
.family-home-section h2{margin:0 0 var(--spacing-2);padding-inline:var(--spacing-1);font-size:var(--impo-meta-size);color:var(--color-text-secondary);font-weight:var(--font-weight-semibold)}
.family-home-card{padding:var(--spacing-3);border:var(--impo-line) solid var(--color-border);border-radius:var(--radius-container);background:var(--color-background-card)}
.family-home-card p{margin:0;color:var(--color-text-secondary);font-size:var(--impo-meta-size)}
.family-home-card>.astryx-button,.family-home-notice{align-self:flex-start}
.family-location-list .family-row{width:100%;min-width:0}
.family-home-face{flex:none;border:2px solid;border-radius:50%;padding:2px}
.family-home-member small{color:var(--color-text-secondary)}
.family-home-photos.family-home-photos{grid-template-columns:repeat(3,minmax(0,1fr));gap:var(--spacing-2)}
.family-member-pin.family-member-pin{height:54px;width:54px;padding:0;background:transparent;overflow:visible}
.family-pin-content{position:relative}
.family-pin-callout{position:absolute;bottom:100%;left:50%;transform:translateX(-50%);margin-bottom:var(--spacing-1);padding:var(--spacing-1) var(--spacing-2);background:var(--color-background-surface);border-radius:var(--radius-full);color:var(--color-text-primary);font-size:var(--impo-meta-size);white-space:nowrap}
@media(max-height:420px){.family-location{--home-sheet-max:calc(100% - 72px)}.family-home-map-actions{padding-bottom:var(--spacing-1)}}
@media(prefers-reduced-motion:reduce){.family-location{--home-sheet-motion:none}}
.group-location-offer{padding:var(--spacing-4);margin-block:var(--spacing-2);border-radius:12px}
.group-home-location-switch{padding:var(--spacing-2) var(--spacing-3) var(--spacing-3)}
.family-gadget-icon{width:36px;height:36px;border-radius:50%;background:var(--color-background-muted);color:var(--color-icon-secondary)}.family-gadget-icon svg{width:18px;height:18px}
.family-map{position:relative;width:100%;height:100%;min-height:inherit;overflow:hidden;background:var(--color-background-muted)}
.family-map-overlay{position:absolute;inset-inline:0;top:0;display:flex;align-items:center;padding:var(--spacing-5);pointer-events:none;z-index:2}
.family-map-overlay>*{pointer-events:auto;max-width:calc(var(--spacing-10) * 9);padding:var(--spacing-3) var(--spacing-4);border-radius:var(--radius-container);background:var(--impo-glass);box-shadow:var(--shadow-low);text-align:center;color:var(--color-text-secondary);font-size:var(--impo-meta-size)}
.family-map-pin{display:flex;flex-direction:column;align-items:center;filter:drop-shadow(0 1px 2px rgb(0 0 0 / .3))}
.family-map-person{display:inline-flex;padding:3px;border-radius:50%;background:var(--color-accent)}
.family-map-face{display:inline-flex;padding:2px;border-radius:50%;background:var(--color-background-surface)}
.family-map-tail{width:12px;height:8px;margin-top:-1px;background:var(--color-accent);clip-path:polygon(0 0,100% 0,50% 100%)}
.family-map-photo .astryx-thumbnail{width:44px;border-radius:var(--radius-element);box-shadow:0 0 0 2px #fff}
.family-card{width:100%;max-width:calc(var(--spacing-10) * 14);gap:var(--spacing-2)}
.family-card-title{font-weight:var(--font-weight-medium);overflow-wrap:anywhere}
.family-card-map{position:relative;height:220px;border-radius:var(--radius-container);overflow:hidden;border:var(--impo-line) solid var(--color-border)}
.family-card-map .family-map{cursor:pointer}
.family-card-open{position:absolute;top:var(--spacing-2);inset-inline-end:var(--spacing-2);z-index:2}
.family-card-skeleton{height:220px;border-radius:var(--radius-container)}
.family-card-photos-skeleton{height:96px;border-radius:var(--radius-element)}
.family-card-note{color:var(--color-text-secondary);font-size:var(--impo-meta-size)}
.family-photo-row{display:flex;gap:var(--spacing-2);overflow-x:auto;padding-bottom:var(--spacing-1)}
.family-photo-row .astryx-thumbnail{width:96px}
.family-photo-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(92px,1fr));gap:var(--spacing-1);width:100%}
.family-photo-grid .astryx-thumbnail{width:100%}
.family-photos-map{position:relative;height:280px;border-radius:var(--radius-container);overflow:hidden;border:var(--impo-line) solid var(--color-border)}
.family-people{display:flex;gap:var(--spacing-2);overflow-x:auto;padding-bottom:var(--spacing-1)}
.family-sheet{min-height:0;max-height:calc(90dvh - var(--spacing-10) * 2)}
.family-sheet-list{flex:1;min-height:0;overflow-y:auto;position:relative}
.family-sheet-map{position:relative;height:260px;flex-shrink:0;border-radius:var(--radius-container);overflow:hidden}
.family-sheet-photo{width:min(100%, 60dvh * var(--photo-ratio, 1));border-radius:var(--radius-container);background:var(--color-background-muted);overflow:hidden}
.family-sheet-photo img{display:block;width:100%;height:100%}
.family-stop-time{min-width:calc(var(--spacing-10) * 4);flex-shrink:0;font-variant-numeric:tabular-nums}.family-stop-place{color:var(--color-text-primary);overflow-wrap:anywhere}
li.family-card-item{list-style:none;margin-inline-start:calc(-1 * var(--spacing-5))}
`;

export function FamilyPlacesStyles() {
  return (
    <style href="impo-family-places" precedence="default">
      {css}
    </style>
  );
}
