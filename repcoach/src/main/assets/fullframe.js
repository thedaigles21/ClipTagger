// Rep Coach: let the workout fill the screen by covering Claude's own top bar.
// The biggest frame on the page (the workout) is pinned over the whole window, but only
// after Rep Coach itself reports that it has loaded ({repcoach:'full'}), so Claude's own
// loading screens, sign-in and permission prompts are never covered. Rep Coach sends
// {repcoach:'normal'} before anything that may need a Claude prompt.
(function () {
  if (window.__rcFull) return;
  window.__rcFull = 1;
  var want = false, lastMsg = 0;
  addEventListener('message', function (e) {
    var d = e.data;
    if (d && typeof d === 'object' && (d.repcoach === 'full' || d.repcoach === 'normal')) { want = d.repcoach === 'full'; lastMsg = Date.now(); apply(); }
  });
  var st = document.createElement('style');
  st.textContent =
    'iframe.rc-full{position:fixed!important;top:0!important;left:0!important;right:auto!important;bottom:auto!important;' +
    'width:100vw!important;height:100vh!important;height:100dvh!important;max-width:none!important;max-height:none!important;min-width:0!important;' +
    'z-index:2147483000!important;border:0!important;border-radius:0!important;margin:0!important;padding:0!important;transform:none!important;' +
    'clip-path:none!important;visibility:visible!important;opacity:1!important}' +
    '.rc-anc{transform:none!important;filter:none!important;backdrop-filter:none!important;perspective:none!important;contain:none!important;' +
    'will-change:auto!important;container-type:normal!important;clip-path:none!important}';
  (document.head || document.documentElement).appendChild(st);
  function dialogOpen() {
    return !!document.querySelector('[role=dialog],[role=alertdialog],[aria-modal=true]');
  }
  function apply() {
    if (!st.isConnected) (document.head || document.documentElement).appendChild(st);
    var dlg = dialogOpen();
    var frames = document.querySelectorAll('iframe'), best = null, bestArea = 0;
    var vw = innerWidth, vh = innerHeight;
    for (var i = 0; i < frames.length; i++) {
      var f = frames[i], r = f.getBoundingClientRect(), area = r.width * r.height;
      if (f.classList.contains('rc-full')) area = vw * vh * 2;
      if (area > bestArea) { bestArea = area; best = f; }
    }
    if (best && bestArea < vw * vh * 0.3) best = null; // only the big workout frame
    var on = want && best && !dlg;
    var old = document.querySelectorAll('.rc-anc');
    for (var k = 0; k < old.length; k++) if (!on || !old[k].contains(best)) old[k].classList.remove('rc-anc');
    if (on) for (var a = best.parentElement; a && a !== document.documentElement; a = a.parentElement) a.classList.add('rc-anc');
    for (var j = 0; j < frames.length; j++) if (frames[j] !== best || !on) frames[j].classList.remove('rc-full');
    if (on) best.classList.add('rc-full');
  }
  new MutationObserver(apply).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['role', 'aria-modal'] });
  setInterval(apply, 700);
  apply();
})();
