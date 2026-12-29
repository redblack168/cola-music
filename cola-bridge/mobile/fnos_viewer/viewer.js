const base = '/app/coladic'
const el = name => document.getElementById(name)
let link
let finished = false
const timer = setTimeout(() => fail('连接超时，请检查飞牛浏览器是否正在运行。'), 26000)
el('retry').onclick = () => location.reload()
function message(title, text) {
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
  if (finished) return
  link = new RFB(el('screen'), 'wss://' + location.host + base + '/display',
    {wsProtocols: ['binary', 'cola.' + data.ticket]})
  link.scaleViewport = true
  link.resizeSession = false
  link.addEventListener('connect', () => {
    clearTimeout(timer)
    el('notice').hidden = true
    link.focus()
  })
  link.addEventListener('disconnect', async () => {
    if (finished) return
    try { if ((await getStatus()).ready) return success() } catch {}
    fail('显示窗口已关闭。请确认没有其他登录窗口，再点重新连接。')
  })
}
openViewer().catch(() => fail('请检查飞牛应用是否运行，并使用机主账号重新登录飞牛。'))
