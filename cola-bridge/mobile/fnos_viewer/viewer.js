const base = '/app/coladic'
const el = name => document.getElementById(name)
let link
let finished = false
const timer = setTimeout(() => fail('连接超时，请检查飞牛浏览器是否正在运行。'), 26000)
el('retry').onclick = () => location.reload()
function enablePaste(keysyms) {
  // Only an explicit OS paste into the focused viewer is accepted. No
  // clipboard permissions, history, storage or separate upload endpoint.
  const target = el('paste')
  const canvas = el('screen')
  const hint = el('hint')
  const prompt = '先点远程输入框，再按 Ctrl + V'
  hint.textContent = prompt
  const onPaste = event => {
    event.preventDefault()
    event.stopPropagation()
    if (!event.isTrusted || finished || !el('notice').hidden) return
    const text = event.clipboardData?.getData('text/plain')
    if (!text || text.length > 512 || /[\x00-\x1f\x7f-\x9f\u2028\u2029]/u.test(text)) {
      hint.textContent = '请复制单行纯文本，最多 512 个字符'
      return
    }
    link.focus()
    // Release keyboard modifiers before sending printable key events.
    // Keep selection transfer disabled on the NAS display.
    for (const [key, code] of [[0xffe3,'ControlLeft'], [0xffe4,'ControlRight'],
             [0xffeb,'MetaLeft'], [0xffec,'MetaRight'], [0xffe1,'ShiftLeft'], [0xffe2,'ShiftRight']]) {
      link.sendKey(key, code, false)
    }
    for (const character of text) link.sendKey(keysyms.lookup(character.codePointAt(0)))
    hint.textContent = '已发送到当前输入框，请核对后登录'
    setTimeout(() => { if (!finished) hint.textContent = prompt }, 3200)
  }
  target.addEventListener('paste', onPaste)
  target.addEventListener('beforeinput', e => e.preventDefault())
  target.addEventListener('drop', e => e.preventDefault())
  target.addEventListener('input', () => target.replaceChildren())
  target.addEventListener('focus', () => { hint.textContent = '现在按 Ctrl + V 粘贴到远程选中的位置' })
  target.contentEditable = 'true'
  target.hidden = false
  canvas.addEventListener('paste', onPaste, true)
  canvas.addEventListener('keydown', event => {
    if (event.isTrusted && (event.ctrlKey || event.metaKey) && !event.altKey && event.code === 'KeyV') {
      event.stopImmediatePropagation()
      target.focus()
    }
  }, true)
}
function message(title, text) {
  el('paste').hidden = true
  el('hint').textContent = ''
  clearTimeout(timer)
  el('heading').textContent = title
  el('info').textContent = text
  el('notice').hidden = false
}
function fail(text) {
  if (finished) return
  finished = true
  link?.disconnect()
  message('暂时无法打开 DIC Music', text)
}
async function getStatus() {
  const r = await fetch(base + '/status', {headers: {'X-Cola-Viewer': '1'}, cache:'no-store', signal: AbortSignal.timeout(6000)})
  if (!r.ok) throw Error('unavailable')
  return await r.json()
}
function success() {
  finished = true
  message('DIC Music 已登录', '现在可以关闭此页，在 Cola Music 中点「搜索更多音源」。')
  el('retry').hidden = true
  link?.disconnect()
}
async function openViewer() {
  const data = await getStatus()
  if (data.ready) return success()
  if (location.origin !== data.origin || !window.isSecureContext) {
    message('请通过飞牛 HTTPS 登录', '请在加密页面使用你的飞牛管理员账号。')
    el('retry').hidden = true
    el('secure').href = data.origin + base + '/'
    el('secure').hidden = false
    return
  }
  const {default: RFB} = await import('/app/coladic/core/rfb.js')
  const {default: keysyms} = await import('/app/coladic/core/input/keysymdef.js')
  if (finished) return
  link = new RFB(el('screen'), 'wss://' + location.host + base + '/display',
    {wsProtocols: ['binary', 'cola.' + data.ticket]})
  link.scaleViewport = true
  link.resizeSession = false
  link.addEventListener('connect', () => {
    clearTimeout(timer)
    el('notice').hidden = true
    enablePaste(keysyms)
    link.focus()
  })
  link.addEventListener('disconnect', async () => {
    if (finished) return
    try { if ((await getStatus()).ready) return success() } catch {}
    fail('显示窗口已关闭。请确认没有其他登录窗口，再点重新连接。')
  })
}
openViewer().catch(() => fail('请检查飞牛应用是否运行，并使用机主账号重新登录飞牛。'))
