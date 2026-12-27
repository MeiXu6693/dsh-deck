// This action is available only in the local default profile started by Deck.
window.__ModuleLoader__.load({ id: 'deck-recovery', factory: require => {
  const React = require('react')
  const { Button, Modal } = require('@deepseek-ai/dsh-client-ui-primitives')
  const h = React.createElement
  const bridge = window.DeckRescueBridge
  const files = { Plugins: '原插件', Web: 'Web 配置', Home: '全局配置' }
  let sequence = 0

  function Repair() {
    const [file, setFile] = React.useState('')
    const [state, setState] = React.useState({})
    const [draft, setDraft] = React.useState('')
    const [disabled, setDisabled] = React.useState([])
    const [busy, setBusy] = React.useState(false)
    const [note, setNote] = React.useState('')
    const pending = React.useRef(0)
    React.useEffect(() => () => { pending.current = 0 }, [])

    function call(action, target = file) {
      if (busy) return
      const id = ++sequence
      pending.current = id
      setBusy(true)
      setNote('')
      if (action === 'read') {
        setFile(target)
        setState({})
        setDisabled([])
      }
      const finish = message => {
        if (pending.current !== id) return
        pending.current = 0
        setBusy(false)
        setNote(message)
      }
      const timer = setTimeout(() => finish('操作超时，请重新打开。'), 30000)
      bridge.onmessage = event => {
        const result = JSON.parse(event.data)
        if (result.id !== id || pending.current !== id) return
        clearTimeout(timer)
        if (!result.ok) return finish(result.error || '操作失败')
        if (action === 'read') {
          setState(result)
          setDraft(result.text || '')
          finish('')
        } else {
          setState({ saved: true })
          finish('已保存，原文件已有备份。')
        }
      }
      bridge.postMessage(JSON.stringify({ id, action, file: target, revision: state.revision, text: draft, disabled }))
    }

    const button = (label, click, primary, inactive) => h(Button, {
      variant: primary ? 'primary' : 'outline', size: 'sm', onClick: click, disabled: busy || inactive,
    }, label)
    if (!file) return button('修复原配置', () => call('read', 'Plugins'))
    const ready = Boolean(state.revision)
    const restart = () => {
      setBusy(true)
      bridge.postMessage(JSON.stringify({ action: 'restart', id: ++sequence }))
    }
    const close = () => {
      pending.current = 0
      setBusy(false)
      setFile('')
      setState({})
      setDraft('')
    }
    return h(Modal, {
      open: true, onClose: close, closeLabel: '关闭', title: '修复原配置',
      description: '当前使用默认配置。修改会先备份原文件，重启后生效。',
      footer: h(React.Fragment, null,
        ready && state.backup && button('还原备份', () => call('restore')),
        button('重试原配置', restart, state.saved),
        ready && file !== 'Plugins' && button('保存', () => call('save'), true, draft === state.text),
        ready && file === 'Plugins' && (state.invalid
          ? button('重建基础清单', () => call('reset'), true)
          : disabled.length > 0 && button('停用所选', () => call('disable'), true))),
    }, h('div', { style: { display: 'grid', gap: 12, fontSize: 14, minWidth: 0 } },
      h('div', { style: { display: 'flex', flexWrap: 'wrap', gap: 6 } },
        ...Object.keys(files).map(key => h(React.Fragment, { key },
          button(files[key], () => call('read', key), key === file)))),
      ready && file === 'Plugins' && (state.invalid
        ? '插件清单损坏。可备份后重建基础清单，已安装的文件会保留。'
        : state.plugins.length === 0 ? '原配置没有启用额外插件。'
          : h(React.Fragment, null, '勾选要停用的插件，保留安装文件。',
            ...state.plugins.map(name => h('label', {
              key: name, style: { display: 'flex', alignItems: 'center', gap: 8, overflowWrap: 'anywhere' },
            }, h('input', { type: 'checkbox', checked: disabled.includes(name), disabled: busy,
              onChange: event => setDisabled(event.target.checked ? [...disabled, name] : disabled.filter(x => x !== name)),
            }), name)))),
      ready && file !== 'Plugins' && h('textarea', {
        value: draft, spellCheck: false, autoCapitalize: 'off', disabled: busy,
        onChange: event => setDraft(event.target.value), 'aria-label': files[file],
        style: { width: '100%', minHeight: '32vh', font: '13px/1.55 monospace', color: 'inherit',
          background: 'transparent', padding: 10, border: '1px solid #8885', borderRadius: 8, boxSizing: 'border-box' },
      }),
      (note || busy) && h('div', { role: 'status' }, note || '正在处理…')))
  }

  function apply(ctx) {
    if (!bridge) return
    ctx.slots.inject('settings.action', () => ctx.slots.register({
      name: 'settings.action', id: 'open-document', order: 0, priority: -1,
    }, Repair))
  }
  return { apply, inject: ['slots'] }
} })
