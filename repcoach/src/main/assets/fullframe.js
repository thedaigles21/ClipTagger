// Rep Coach: let the workout page fill the screen by hiding Claude's own top bar.
// It enlarges the frame the workout runs in; it never touches Claude's sign-in or
// permission dialogs (while one is open, the normal layout comes back).
(function () {
  if (window.__rcFull) return;
  window.__rcFull = 1;
  var st = document.createElement('style');
  st.textContent = 'iframe.rc-full{position:fixed!important;top:0!important;left:0!important;right:0!important;bottom:0!important;' +
    'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;' +
    'z-index:40!important;border:0!important;border-radius:0!important;margin:0!important;transform:none!important}' +
    '.rc-anc{transform:none!important;filter:none!important;backdrop-filter:none!important;perspective:none!important;contain:none!important;will-change:auto!important;container-type:normal!important}';
  document.documentElement.appendChild(st);
  function onArtifact() { return location.pathname.indexOf('/artifact/') === 0; }
  function apply() {
    var dlg = document.querySelector('[role=dialog],[role=alertdialog]');
    var frames = document.querySelectorAll('iframe'), best = null, bestArea = 0;
    var vw = innerWidth, vh = innerHeight;
    for (var i = 0; i < frames.length; i++) {
      var f = frames[i], r = f.getBoundingClientRect(), area = r.width * r.height;
      if (f.classList.contains('rc-full')) area = vw * vh * 2;
      if (area > bestArea) { bestArea = area; best = f; }
    }
    if (best && bestArea < vw * vh * 0.4) best = null; // only the big workout frame
    var on = best && !dlg && onArtifact();
    var old = document.querySelectorAll('.rc-anc');
    for (var k = 0; k < old.length; k++) if (!on || !old[k].contains(best)) old[k].classList.remove('rc-anc');
    if (on) for (var a = best.parentElement; a && a !== document.documentElement; a = a.parentElement) a.classList.add('rc-anc');
    for (var j = 0; j < frames.length; j++) {
      if (frames[j] !== best || dlg || !onArtifact()) frames[j].classList.remove('rc-full');
    }
    if (best && !dlg && onArtifact()) best.classList.add('rc-full');
  }
  new MutationObserver(apply).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['role'] });
  setInterval(apply, 1000);
  apply();
})();
