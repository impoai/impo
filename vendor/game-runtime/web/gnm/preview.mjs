// The player owns the button and the video. Never insert them into the game frame.
export function mountPreview({ container, label }, video, signal) {
  const tile = document.createElement('button');
  tile.type = 'button';
  tile.setAttribute('aria-label', label);
  const mint = '#60ffca', amber = '#ffc55c';
  Object.assign(tile.style, {
    position:'absolute', zIndex:'4', display:'block', padding:'0', margin:'0', border:'none',
    minWidth:'0', minHeight:'0', isolation:'isolate', borderRadius:'24%', overflow:'hidden',
    background:'#17191d', boxShadow:'0 3px 12px #0006', cursor:'pointer', pointerEvents:'auto',
    touchAction:'manipulation', userSelect:'none', webkitTouchCallout:'none',
  });
  video.disablePictureInPicture = video.disableRemotePlayback = true;
  Object.assign(video.style, {
    display:'block', width:'100%', height:'100%', objectFit:'cover', transform:'scaleX(-1)', pointerEvents:'none',
  });
  const rim = document.createElement('span');
  Object.assign(rim.style, {
    position:'absolute', inset:'0', border:'2px solid #fffd', borderRadius:'inherit', pointerEvents:'none',
  });
  const dot = document.createElement('span');
  Object.assign(dot.style, {
    position:'absolute', width:'9px', height:'9px', right:'9%', bottom:'9%',
    borderRadius:'50%', background:'#fff', boxShadow:'0 0 0 1px #0009', pointerEvents:'none',
  });
  const guide = document.createElement('span');
  Object.assign(guide.style, {
    position:'absolute', inset:'15% 24%', border:'2px dashed ' + amber,
    borderRadius:'50%', boxShadow:'0 0 3px #0008', pointerEvents:'none', display:'none',
  });
  tile.append(video, rim, guide, dot);
  let right = true, found, flash;
  const place = () => {
    const w = container.clientWidth, h = container.clientHeight;
    const side = Math.floor(Math.min(88, .22*w, .18*h)) + 'px';
    Object.assign(tile.style, {
      width:side, height:side, top:Math.min(56,.16*h) + 'px',
      right:right ? '8px' : 'auto', left:right ? 'auto' : '8px',
    });
  };
  for (const name of ['pointerdown','touchstart','mousedown','contextmenu']) {
    tile.addEventListener(name, e => {
      e.stopPropagation();
      if (name === 'contextmenu' || name === 'mousedown') e.preventDefault();
    }, { signal });
  }
  tile.addEventListener('click', e => {
    e.stopPropagation();
    right = !right;
    place();
  }, { signal });
  const resize = new ResizeObserver(place);
  signal.addEventListener('abort', () => {
    resize.disconnect();
    flash?.cancel();
    tile.remove();
  }, { once:true });
  place();
  resize.observe(container);
  container.append(tile);
  return {
    track(visible) {
      if (found === visible) return;
      found = visible;
      if (!found) flash?.cancel();
      guide.style.display = found ? 'none' : 'block';
      dot.style.background = rim.style.borderColor = found ? mint : amber;
    },
    hit() {
      if (!found) return;
      flash?.cancel();
      const width = matchMedia('(prefers-reduced-motion: reduce)').matches ? '4px' : '6px';
      flash = rim.animate?.([{borderWidth:width, borderColor:'#fff'}, {borderWidth:'2px', borderColor:mint}],
        { duration:220, easing:'ease-out' });
    },
  };
}
