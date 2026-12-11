// language toggle, scroll-spy, reveal-on-scroll
(function () {
  var root = document.documentElement;
  root.classList.add('js'); // only hide .rv once this script is actually running
  var titles = { zh: '周果 Guo Zhou · 具身智能 AI Infra', en: 'Guo Zhou 周果 · Embodied AI Infrastructure' };
  function setLang(l) {
    root.setAttribute('data-lang', l);
    root.lang = l === 'en' ? 'en' : 'zh-CN';
    document.title = titles[l];
    try { localStorage.setItem('lang', l); } catch (e) {}
  }
  setLang(root.getAttribute('data-lang') === 'en' ? 'en' : 'zh');
  document.getElementById('lang').addEventListener('click', function () {
    setLang(root.getAttribute('data-lang') === 'en' ? 'zh' : 'en');
  });


  // photo lightbox for links with class "ph"
  var phs = Array.prototype.slice.call(document.querySelectorAll('a.ph'));
  if (phs.length) {
    var box = null, idx = 0;
    function show(i) {
      idx = (i + phs.length) % phs.length;
      var a = phs[idx];
      box.querySelector('img').src = a.getAttribute('href');
      box.querySelector('.cap').textContent = a.getAttribute('data-caption') || ((idx + 1) + ' / ' + phs.length);
    }
    function close() { if (box) { box.remove(); box = null; document.removeEventListener('keydown', key); } }
    function key(e) {
      if (e.key === 'Escape') close();
      else if (e.key === 'ArrowRight') show(idx + 1);
      else if (e.key === 'ArrowLeft') show(idx - 1);
    }
    phs.forEach(function (a, i) {
      a.addEventListener('click', function (e) {
        e.preventDefault();
        box = document.createElement('div');
        box.className = 'lb';
        box.innerHTML = '<img alt=""><span class="cap"></span><button class="x" aria-label="Close">×</button>' +
          '<button class="prev" aria-label="Previous">‹</button><button class="next" aria-label="Next">›</button>';
        box.addEventListener('click', function (ev) {
          var t = ev.target;
          if (t.classList.contains('prev')) show(idx - 1);
          else if (t.classList.contains('next')) show(idx + 1);
          else if (t.tagName !== 'IMG') close();
        });
        document.body.appendChild(box);
        document.addEventListener('keydown', key);
        show(i);
      });
    });
  }

  if (!('IntersectionObserver' in window)) {
    document.querySelectorAll('.rv').forEach(function (el) { el.classList.add('in'); });
    return;
  }
  var io = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (e.isIntersecting) { e.target.classList.add('in'); io.unobserve(e.target); }
    });
  }, { rootMargin: '0px 0px -8% 0px' });
  document.querySelectorAll('.rv').forEach(function (el) { io.observe(el); });

  var links = {};
  document.querySelectorAll('.nav a').forEach(function (a) { links[a.getAttribute('href').slice(1)] = a; });
  var spy = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      var a = links[e.target.id];
      if (a && e.isIntersecting) {
        Object.keys(links).forEach(function (k) { links[k].classList.remove('on'); });
        a.classList.add('on');
      }
    });
  }, { rootMargin: '-45% 0px -50% 0px' });
  Object.keys(links).forEach(function (id) { var s = document.getElementById(id); if (s) spy.observe(s); });
})();
