/**
 * dsh-deck-bridge — DSH Web「APP 设置」分区。
 *
 * 只做一件事：把 Deck 的 APP 设置注册成 settings.section。
 * 滑动/返回导航由 dsh-deck-touch 独立负责，这里不再安装 window.DeckShellNav。
 */
window.__ModuleLoader__.load({id:`dsh-deck-bridge`,factory:require=>{
  const React = require('react');
  const inject = ['slots'];

  function readSettings() {
    try {
      const bridge = window.DeckShellBridge;
      if (!bridge || typeof bridge.getAppSettings !== 'function') return null;
      return JSON.parse(bridge.getAppSettings());
    } catch (error) {
      return null;
    }
  }

  function valueOf(flag) {
    if (flag === true) return '已授权';
    if (flag === false) return '未授权';
    return '—';
  }

  function row(title, desc, value, onClick) {
    return React.createElement('div', {
      onClick,
      style: { display: 'flex', alignItems: 'center', gap: '8px', padding: '16px 0',
        borderBottom: '0.5px solid var(--dsw-alias-border-l2)', cursor: onClick ? 'pointer' : undefined }
    },
      React.createElement('div', { style: { flex: '1', minWidth: '0' } },
        React.createElement('div', { style: { fontSize: '14px', lineHeight: '22px',
          color: 'var(--dsw-alias-label-primary)' } }, title),
        desc ? React.createElement('div', { style: { fontSize: '12px', lineHeight: '18px',
          color: 'var(--dsw-alias-label-tertiary)' } }, desc) : null),
      React.createElement('div', { style: { flex: 'none', fontSize: '14px', lineHeight: '22px',
        color: 'var(--dsw-alias-label-secondary)' } }, value));
  }

  function group(title, rows) {
    return React.createElement('div', { key: title },
      React.createElement('div', { style: { fontSize: '14px', fontWeight: 500, lineHeight: '22px',
        color: 'var(--dsw-alias-label-primary)', padding: '20px 0 2px' } }, title),
      rows);
  }

  function AppSettingsSection() {
    const state = readSettings() || {};
    const host = state.host || {};
    const permissions = state.permissions || {};
    const archive = state.autoArchive || {};
    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', width: '100%' } },
      React.createElement('div', { style: { fontSize: '16px', fontWeight: 500, lineHeight: '24px',
        color: 'var(--dsw-alias-label-primary)', padding: '8px 0 4px' } }, 'APP 设置'),
      group('连接', [
        row('DSH 连接', '本机 WebShell host', host.alive ? '运行中' : '未连接'),
        row('手机连接', 'USB / 无线 ADB、内置 shell', state.phone || '检查'),
        row('Shizuku', '授权、服务状态', state.shizuku || '检查')
      ]),
      group('权限', [
        row('麦克风', '语音输入与通话', valueOf(permissions.microphone)),
        row('相机', '拍照与扫码', valueOf(permissions.camera)),
        row('通知', '常驻保活与任务提醒', valueOf(permissions.notifications)),
        row('悬浮窗', '画中画与悬浮面板', permissions.overlay ? '已授权' : '去授权', () => {
          try { window.DeckShellBridge.requestOverlayPermission() } catch (error) {}
        }),
        row('无障碍', '屏幕读取与自动操作', valueOf(permissions.accessibility)),
        row('通知使用权', '读取通知内容', valueOf(permissions.notificationListener))
      ]),
      group('能力', [
        row('画中画', '离开 Deck 后悬浮查看任务', state.pip === false ? '已关闭' : '已保留'),
        row('Teach', '演示一次生成技能', state.teach === false ? '已关闭' : '已保留'),
        row('小窗自动消失', '默认关闭；开着时任务结束收窗', state.previewAutoHide ? '开启' : '关闭', () => {
          try {
            window.DeckShellBridge.setPreviewAutoHide(!state.previewAutoHide);
            window.location.reload();
          } catch (error) {}
        }),
        row('自动归档会话', '最多 ' + (archive.maxSessions ?? 20) + ' 个 / ' + (archive.maxDays ?? 7) + ' 天', archive.enabled === false ? '关闭' : '开启')
      ]),
      group('会话', [
        row('当前会话', '自动归档只改变归档状态，不删除', state.sessions || '—'),
        row('显示全部', '包含已归档会话', '查看')
      ]),
      group('诊断与关于', [
        row('Host', '端口与运行状态', host.alive ? '运行中' : '未连接'),
        row('版本', 'Deck / DSH runtime', state.version || '—')
      ]));
  }

  function apply(ctx) {
    ctx.slots.inject('settings.section', () => ctx.slots.register({
      name: 'settings.section', id: 'app', order: -100, label: () => 'APP 设置'
    }, AppSettingsSection));
  }

  return { apply, inject };
}});
