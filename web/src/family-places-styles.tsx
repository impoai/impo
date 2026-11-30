// The Location page, the Family's Photos page and the trail and photo cards in replies. One stylesheet, hoisted
// and shared by every component that renders it (React keeps a single copy per `href`).
const css = `
.family-gadget-city-pin{padding:10px;border-radius:50%;border:1px dashed var(--color-border);background:var(--color-background-surface);color:var(--color-icon-secondary)}
.family-location-page,.family-photos-page{flex:1;min-height:0}
.family-location-page{height:100%}
.family-location{flex:1;min-height:0;display:flex;flex-direction:column}
.family-location-map{position:relative;flex:1;min-height:calc(var(--spacing-10) * 8)}
.family-location-list{flex-shrink:0;max-height:calc(var(--spacing-10) * 7);overflow-y:auto;padding:var(--spacing-3) var(--spacing-4);border-top:var(--impo-line) solid var(--color-border)}
@media(min-width:900px){
  .family-location{flex-direction:row-reverse}
  .family-location-list{width:calc(var(--spacing-10) * 9);max-height:none;border-top:0;border-inline-end:var(--impo-line) solid var(--color-border);padding:var(--spacing-4)}
}
.family-location-list .family-row{width:100%}
.family-gadget-icon{width:36px;height:36px;border-radius:50%;background:var(--color-background-muted);color:var(--color-icon-secondary)}.family-gadget-icon svg{width:18px;height:18px}
.family-location-section{padding:var(--spacing-4) var(--spacing-2) var(--spacing-1)}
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
