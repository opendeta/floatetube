/*
 * FloatTube page script — injected into every YouTube page.
 *
 * It does three things:
 *  1. adds a floating "FloatTube" button (always works, YouTube DOM independent),
 *  2. best effort: appends "Floating Mode" / "Play Audio" into YouTube's own "..." popup menus,
 *  3. reports the currently open video id/title back to the native layer.
 */
(function () {
  if (window.__floattube_installed) { return; }
  window.__floattube_installed = true;

  var ID_RE = /[?&]v=([A-Za-z0-9_-]{11})/;
  var ALT_RE = /\/(shorts|embed|live)\/([A-Za-z0-9_-]{11})/;

  function currentId() {
    try {
      var m = location.href.match(ID_RE);
      if (m) { return m[1]; }
      m = location.href.match(ALT_RE);
      if (m) { return m[2]; }
    } catch (e) {}
    return "";
  }

  function currentTitle() {
    try {
      var t = document.title || "";
      t = t.replace(/\s*-\s*YouTube\s*$/, "");
      return t.trim();
    } catch (e) { return ""; }
  }

  function send(action) {
    try {
      if (window.FloatTubeBridge && window.FloatTubeBridge.onAction) {
        window.FloatTubeBridge.onAction(action, currentId(), currentTitle());
      }
    } catch (e) {}
  }

  // ---------- native hooks ----------
  window.__ft_pausePage = function () {
    try {
      var vids = document.querySelectorAll("video");
      for (var i = 0; i < vids.length; i++) {
        try { vids[i].pause(); } catch (e) {}
      }
    } catch (e) {}
  };
  window.__ft_send = send;
  window.__ft_id = currentId;
  window.__ft_title = currentTitle;

  // ---------- floating button ----------
  function makeFab() {
    if (!document.body) { return; }
    if (document.getElementById("__ft_fab")) { return; }
    var b = document.createElement("div");
    b.id = "__ft_fab";
    b.title = "FloatTube";
    b.style.cssText = [
      "position:fixed", "right:12px", "bottom:104px", "z-index:2147483646",
      "width:46px", "height:46px", "border-radius:23px",
      "background:linear-gradient(135deg,#ff2d55,#ff7a2d)",
      "box-shadow:0 6px 18px rgba(0,0,0,.45)",
      "display:flex", "align-items:center", "justify-content:center",
      "cursor:pointer", "user-select:none", "-webkit-tap-highlight-color:transparent",
      "border:2px solid rgba(255,255,255,.85)"
    ].join(";");
    b.innerHTML =
      '<svg width="24" height="24" viewBox="0 0 24 24" fill="#ffffff">' +
      '<path d="M8 5v14l11-7z"/></svg>';
    var longPressed = false;
    var pressTimer = null;
    function startPress() {
      longPressed = false;
      if (pressTimer) { clearTimeout(pressTimer); }
      pressTimer = setTimeout(function () {
        pressTimer = null; longPressed = true; send("quick");
      }, 650);
    }
    function endPress() {
      if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; }
    }
    b.addEventListener("touchstart", startPress, true);
    b.addEventListener("touchend", endPress, true);
    b.addEventListener("touchcancel", endPress, true);
    b.addEventListener("mousedown", startPress, true);
    b.addEventListener("mouseup", endPress, true);
    b.addEventListener("click", function (e) {
      e.preventDefault(); e.stopPropagation();
      if (longPressed) { longPressed = false; return; }
      send("open_sheet");
    }, true);
    document.body.appendChild(b);
  }

  // ---------- best effort: YouTube's own "..." menu ----------
  var MENU_SELECTORS = [
    "tp-yt-paper-listbox",
    "ytm-menu-popup-renderer",
    "[role='menu']",
    ".ytp-popup",
    "ytd-menu-popup-renderer"
  ];

  function findList(node) {
    if (!node || node.nodeType !== 1) { return null; }
    for (var i = 0; i < MENU_SELECTORS.length; i++) {
      var sel = MENU_SELECTORS[i];
      try {
        if (node.matches && node.matches(sel)) { return node; }
        var inner = node.querySelector ? node.querySelector(sel) : null;
        if (inner) { return inner; }
      } catch (e) {}
    }
    return null;
  }

  function addItem(list, label, action) {
    if (!list || list.__ft_done) { return; }
    list.__ft_done = true;
    [["Floating Mode", "float"], ["Play Audio", "audio"]].forEach(function (pair) {
      var item = document.createElement("div");
      item.setAttribute("data-floattube", pair[1]);
      item.style.cssText = [
        "padding:12px 18px", "font:500 15px Roboto,Arial,sans-serif",
        "color:#0f0f0f", "background:transparent", "display:flex",
        "align-items:center", "gap:12px", "cursor:pointer"
      ].join(";");
      item.innerHTML =
        '<span style="display:inline-block;width:18px;height:18px;border-radius:4px;' +
        'background:linear-gradient(135deg,#ff2d55,#ff7a2d)"></span>' +
        '<span style="flex:1">' + pair[0] + '</span>';
      item.addEventListener("click", function (e) {
        e.preventDefault(); e.stopPropagation();
        send(pair[1]);
      }, true);
      list.appendChild(item);
    });
  }

  function scan(root) {
    try {
      var list = findList(root);
      if (list) { addItem(list); }
      // open shadow roots are not reachable through querySelector
      var all = root.querySelectorAll ? root.querySelectorAll("*") : [];
      for (var i = 0; i < all.length; i++) {
        if (all[i].shadowRoot) { scan(all[i].shadowRoot); }
      }
    } catch (e) {}
  }

  try {
    new MutationObserver(function (muts) {
      for (var i = 0; i < muts.length; i++) {
        var nodes = muts[i].addedNodes;
        for (var j = 0; j < nodes.length; j++) {
          if (nodes[j].nodeType === 1) { scan(nodes[j]); }
        }
      }
    }).observe(document.documentElement, { childList: true, subtree: true });
  } catch (e) {}

  // ---------- navigation bookkeeping ----------
  var lastId = "";
  function tick() {
    makeFab();
    var id = currentId();
    if (id && id !== lastId) {
      lastId = id;
      send("nav");
    }
  }
  ["yt-navigate-finish", "yt-page-data-updated"].forEach(function (ev) {
    document.addEventListener(ev, function () { setTimeout(tick, 350); });
  });
  window.addEventListener("popstate", function () { setTimeout(tick, 350); });
  document.addEventListener("DOMContentLoaded", tick);
  setInterval(tick, 1200);
  tick();
})();
