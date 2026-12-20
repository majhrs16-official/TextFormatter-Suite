/* kernel.js — vista Kernel */
(function (global) {
  'use strict';

  const $ = global.Suite.utils.$;
  const Suite = global.Suite;
  const StateStore = global.StateStore;

  function renderKernel() {
    const st = StateStore.getState();
    const mods = [
      { name: 'sync-discord', v: '1.0.0', present: true, note: 'Gateway v10 + REST' },
      { name: 'sync-telegram', v: '1.0.0', present: true, note: 'sendMessage + getUpdates' },
      { name: 'sync-http', v: '1.0.0', present: true, note: 'webhook + API REST' },
      { name: 'sync-socket', v: '1.0.0', present: true, note: 'TCP/UDP' },
      { name: 'sync-velocity-core', v: '1.0.0', present: true, note: 'Velocity neutral (protocolo/seguridad/ledger)' },
      { name: 'sync-velocity-proxy', v: '1.0.0', present: true, note: 'Rol proxy Velocity' },
      { name: 'sync-velocity-client', v: '1.0.0', present: true, note: 'Sink backend Velocity' },
      { name: 'engine DefaultRouter', v: '1.0.0', present: true, note: 'router neutral del runtime' },
      { name: 'web-editor (this)', v: '1.0.0', present: true, note: 'schema v2.2 · ServiceLoader' },
    ];
    const hasTransform = st.graph.nodes.some(n => n.kind === 'transform');
    const modGrid = $('#modGrid');
    // Only update if transform presence changed
    if (modGrid.dataset.hasTransform === String(hasTransform)) {
      return;
    }
    modGrid.dataset.hasTransform = String(hasTransform);
    modGrid.innerHTML = mods
      .map(m => {
        return (
          '<div class="card"><h3><span style="background:' +
          (m.present ? 'var(--green)' : 'var(--red)') +
          '" class="gr"></span>' +
          Suite.utils.esc(m.name) +
          '<span class="live" style="color:' +
          (m.present ? 'var(--green)' : 'var(--red)') +
          '">●</span></h3>' +
          '<p style="font-size:12px;color:var(--txt2)">' +
          Suite.utils.esc(m.note) +
          '</p>' +
          '</div>'
        );
      })
      .join('');
  }

  global.Suite = global.Suite || {};
  global.Suite.views = global.Suite.views || {};
  Object.assign(global.Suite.views, { renderKernel });
})(window || this);
