// Couchside on phones, computers and TV browsers. Kept to older syntax so that browsers built into TVs can run it.
// Everything from Claude is added as text nodes, never as HTML.
(function () {
  'use strict'
  const $ = id => document.getElementById(id)
  const MAX_TURN_CHARS = 20000

  let account = readJson('account') // { token, email }
  let chat = null // { id, title, updated, turns: [{ role, text }] }
  let running = null
  let login = null

  // ---- Storage: one entry per chat, so that two open tabs don't overwrite each other ----

  function readJson(key) { try { return JSON.parse(localStorage.getItem(key)) } catch (e) { return null } }
  const prefix = () => 'chat:' + account.email + ':'
  function chatKeys() {
    return Object.keys(localStorage).filter(k => k.startsWith(prefix()))
  }
  const savedChats = () => chatKeys().map(readJson).filter(Boolean).sort((a, b) => b.updated - a.updated)
  function saveChat(c) {
    try { localStorage.setItem(prefix() + c.id, JSON.stringify(c)); return true } catch (e) { return false }
  }

  // ---- Server ----

  async function call(method, path, body, signal) {
    const headers = {}
    if (body) headers['content-type'] = 'application/json'
    if (account) headers.authorization = 'Bearer ' + account.token
    let response
    try {
      response = await fetch(path, { method, headers, body: body ? JSON.stringify(body) : undefined, signal })
    } catch (e) {
      if (signal && signal.aborted) throw e
      throw new Error('Can’t reach Couchside. Check your internet connection.')
    }
    if (response.ok) return response
    const problem = await response.json().catch(() => ({}))
    const error = new Error(problem.error || 'Couchside isn’t available right now. Try again in a moment.')
    error.signedOut = response.status === 401
    throw error
  }
  const json = async (method, path, body) => (await call(method, path, body)).json()

  // ---- Signing in: this browser plays the part of both the TV and the phone ----

  function showSignIn(message) {
    $('app').hidden = true
    $('signin').hidden = $('email-form').hidden = false
    $('code-form').hidden = true
    $('signin-message').textContent = message || ''
  }

  function onSubmit(form, work) {
    form.onsubmit = async event => {
      event.preventDefault()
      const button = form.querySelector('button')
      button.disabled = true
      $('signin-message').textContent = ''
      try { await work() } catch (e) { $('signin-message').textContent = e.message } finally { button.disabled = false }
    }
  }

  onSubmit($('email-form'), async () => {
    const device = await json('POST', '/v1/device')
    const sent = await json('POST', '/link/email', { code: device.code, email: $('email').value })
    login = { secret: device.secret, id: sent.login }
    $('email-form').hidden = true
    $('code-form').hidden = false
    $('digits').value = ''
    $('digits').focus()
    $('signin-message').textContent = 'Code sent. Check your inbox and spam folder.'
  })

  onSubmit($('code-form'), async () => {
    // If the last step failed, the code is already used up: only the last step should be tried again.
    if (!login.verified) await json('POST', '/link/verify', { login: login.id, digits: $('digits').value.trim() })
    login.verified = true
    const claimed = await json('POST', '/v1/device/claim', { secret: login.secret })
    if (claimed.status !== 'ok') throw new Error('That code has expired. Ask for a new one.')
    account = { token: claimed.token, email: '' }
    try { account.email = (await json('GET', '/v1/account')).email } catch (e) { account = null; throw e }
    try { localStorage.setItem('account', JSON.stringify(account)) } catch (e) { /* stays signed in until the page closes */ }
    login = null
    showApp()
  })

  $('other-email').onclick = () => showSignIn()

  function forgetAccount(message) {
    if (running) running.abort()
    localStorage.removeItem('account')
    account = null
    chat = null
    showSignIn(message)
  }

  // ---- Main screen ----

  function showApp() {
    $('signin').hidden = true
    $('app').hidden = false
    $('who').textContent = account.email
    $('left').textContent = ''
    openChat(null)
    refreshAccount()
  }

  async function refreshAccount() {
    const mine = account
    try {
      const a = await json('GET', '/v1/account')
      if (account === mine) $('left').textContent = a.left + ' of ' + a.limit + (a.plan === 'paid' ? ' questions left this month' : ' free questions left')
    } catch (e) {
      if (account === mine && e.signedOut) forgetAccount(e.message)
    }
  }

  function openChat(saved) {
    if (running) running.abort()
    chat = saved || { id: Date.now().toString(36) + Math.random().toString(36).slice(2, 8), title: '', updated: 0, turns: [] }
    $('status').textContent = ''
    menu(false)
    draw()
    $('scroll').scrollTop = $('scroll').scrollHeight
    // On a touch screen this would pop up the keyboard.
    if (!matchMedia('(pointer: coarse)').matches) $('question').focus()
  }

  function draw() {
    $('title').textContent = chat.title || 'New chat'
    $('delete-chat').hidden = !chat.turns.length
    const turns = $('turns')
    turns.textContent = ''
    if (!chat.turns.length) {
      const empty = add(turns, 'div', 'empty')
      add(empty, 'h3').textContent = 'What would you like to know?'
      add(empty, 'p', 'muted').textContent = 'Chats stay on this device.'
    }
    chat.turns.forEach(drawTurn)
    drawChats()
  }

  function drawTurn(turn) {
    const element = add($('turns'), 'div', turn.role === 'user' ? 'question' : 'answer')
    if (turn.role === 'user') element.textContent = turn.text
    else markdown(element, turn.text)
    return element
  }

  function drawChats() {
    $('chats').textContent = ''
    savedChats().forEach(c => {
      const button = add($('chats'), 'button')
      button.textContent = c.title
      if (c.id === chat.id) button.setAttribute('aria-current', 'true')
      button.onclick = () => openChat(c)
    })
  }

  function menu(open) {
    $('side').classList.toggle('open', open)
    $('shade').hidden = !open
    $('menu').setAttribute('aria-expanded', String(open))
  }
  $('menu').onclick = () => { menu(true); $('new').focus() }
  $('shade').onclick = () => menu(false)
  document.addEventListener('keydown', e => { if (e.key === 'Escape' && !$('shade').hidden) { menu(false); $('menu').focus() } })
  $('new').onclick = () => openChat(null)

  $('delete-chat').onclick = () => {
    if (!confirm('Delete this chat?')) return
    localStorage.removeItem(prefix() + chat.id)
    openChat(null)
  }
  $('sign-out').onclick = async () => {
    if (!confirm('Sign out? This also deletes the chats saved on this device.')) return
    const ending = call('DELETE', '/v1/session').catch(() => {})
    chatKeys().forEach(k => localStorage.removeItem(k))
    forgetAccount()
    await ending
  }
  $('delete-account').onclick = async () => {
    if (!confirm('Delete your account and the chats on this device? Any time left on a plan is lost.')) return
    try {
      await call('DELETE', '/v1/account')
      chatKeys().forEach(k => localStorage.removeItem(k))
      forgetAccount('Your account has been deleted.')
    } catch (e) {
      menu(false)
      $('status').textContent = e.message
    }
  }

  // ---- Asking ----

  const question = $('question')
  function fit() { question.style.height = 'auto'; question.style.height = question.scrollHeight + 2 + 'px' }
  question.oninput = fit
  question.onkeydown = e => {
    if (e.key !== 'Enter' || e.shiftKey || e.isComposing || matchMedia('(pointer: coarse)').matches) return
    e.preventDefault()
    if (!running) ask()
  }
  $('ask').onsubmit = e => {
    e.preventDefault()
    if (running) running.abort()
    else ask()
  }

  async function ask() {
    const text = question.value.trim()
    if (!text) return
    if (text.length > MAX_TURN_CHARS) { $('status').textContent = 'That question is too long. Shorten it and try again.'; return }
    const mine = chat
    const abort = running = new AbortController()
    const shown = () => chat === mine && account
    question.value = ''
    fit()
    $('send').textContent = 'Stop'
    $('status').textContent = ''
    const empty = document.querySelector('.empty')
    if (empty) empty.remove()
    const asked = drawTurn({ role: 'user', text })
    const element = add($('turns'), 'div', 'answer')
    add(element, 'p', 'muted').textContent = 'Thinking…'
    const scroll = $('scroll')
    scroll.scrollTop = scroll.scrollHeight

    let answer = ''
    let note = ''
    let frame = 0
    const paint = () => {
      frame = 0
      if (!shown()) return
      const atEnd = scroll.scrollHeight - scroll.scrollTop - scroll.clientHeight < 80
      element.textContent = ''
      markdown(element, answer)
      if (atEnd) scroll.scrollTop = scroll.scrollHeight
    }
    try {
      const response = await call('POST', '/v1/ask', { screen: 'web', turns: mine.turns.concat({ role: 'user', text }) }, abort.signal)
      note = await readAnswer(response.body.getReader(), delta => {
        answer += delta
        if (!frame) frame = requestAnimationFrame(paint)
      })
      if (!answer.trim()) throw new Error('No answer came back. Please try again.')
    } catch (e) {
      if (e.signedOut && shown()) return forgetAccount(e.message)
      note = abort.signal.aborted ? 'Stopped.' : e.message
    } finally {
      cancelAnimationFrame(frame)
      if (running === abort) { running = null; $('send').textContent = 'Ask' }
    }

    if (answer.trim() && account) {
      mine.turns.push({ role: 'user', text }, { role: 'assistant', text: answer })
      if (!mine.title) mine.title = text.replace(/\s+/g, ' ').slice(0, 60)
      mine.updated = Date.now()
      if (!saveChat(mine)) note = 'This device is out of space, so this chat isn’t saved. Delete some older chats.'
    }
    if (!account) return
    if (shown()) {
      if (answer.trim()) {
        paint()
        $('title').textContent = mine.title
        $('delete-chat').hidden = false
      } else {
        asked.remove()
        element.remove()
        if (!mine.turns.length) draw()
        if (!question.value) { question.value = text; fit() }
      }
      $('status').textContent = note
    }
    drawChats()
    refreshAccount()
  }

  /** Reads the event stream. Returns the note shown under the answer, or throws if it ended badly. */
  async function readAnswer(reader, onText) {
    const decoder = new TextDecoder()
    let buffer = ''
    for (;;) {
      let part
      try { part = await reader.read() } catch (e) { throw new Error('The connection dropped before the answer finished.') }
      if (part.done) throw new Error('The connection dropped before the answer finished.')
      buffer += decoder.decode(part.value, { stream: true })
      let end
      while ((end = buffer.indexOf('\n\n')) >= 0) {
        const event = /^event: (.*)$/m.exec(buffer.slice(0, end))
        const data = /^data: (.*)$/m.exec(buffer.slice(0, end))
        buffer = buffer.slice(end + 2)
        if (!event || !data) continue
        const value = JSON.parse(data[1])
        if (event[1] === 'text') onText(value.text)
        if (event[1] === 'error') throw new Error(value.message)
        if (event[1] === 'done') return value.note || ''
      }
    }
  }

  // ---- A small Markdown reader that builds elements directly ----

  function add(parent, tag, className) {
    const element = document.createElement(tag)
    if (className) element.className = className
    return parent.appendChild(element)
  }

  function inline(parent, text) {
    const pattern = /`([^`]+)`|\*\*([^*]+(?:\*[^*]+)*)\*\*|\*([^*\s](?:[^*]*[^*\s])?)\*|\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/
    let match
    while ((match = pattern.exec(text))) {
      parent.appendChild(document.createTextNode(text.slice(0, match.index)))
      if (match[1]) add(parent, 'code').textContent = match[1]
      else if (match[2]) inline(add(parent, 'strong'), match[2])
      else if (match[3]) inline(add(parent, 'em'), match[3])
      else {
        const link = add(parent, 'a')
        link.href = match[5]
        link.target = '_blank'
        link.rel = 'noopener noreferrer'
        link.textContent = match[4]
      }
      text = text.slice(match.index + match[0].length)
    }
    parent.appendChild(document.createTextNode(text))
  }

  function markdown(parent, text) {
    const lines = text.split('\n')
    let paragraph = null
    let list = null
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i]
      let match
      if (/^\s*```/.test(line)) {
        const code = []
        while (++i < lines.length && !/^\s*```/.test(lines[i])) code.push(lines[i])
        add(add(parent, 'pre'), 'code').textContent = code.join('\n')
        paragraph = list = null
      } else if (!line.trim()) {
        paragraph = null
      } else if ((match = /^#{1,6}\s+(.*)$/.exec(line))) {
        inline(add(parent, 'h3'), match[1])
        paragraph = list = null
      } else if (/^\s*([-*_])(\s*\1){2,}\s*$/.test(line)) {
        add(parent, 'hr')
        paragraph = list = null
      } else if ((match = /^\s*(?:[-*•]|(\d{1,9})[.)])\s+(.*)$/.exec(line))) {
        const tag = match[1] ? 'OL' : 'UL'
        if (!list || list.tagName !== tag) {
          list = add(parent, tag)
          if (match[1]) list.start = Number(match[1])
        }
        paragraph = add(list, 'li')
        inline(paragraph, match[2])
      } else {
        if (paragraph) add(paragraph, 'br')
        else {
          // An indented line after a gap still belongs to the list item above it.
          const item = list && /^\s{2,}/.test(line) && list.lastElementChild
          if (item) { add(item, 'br'); paragraph = item } else { paragraph = add(parent, 'p'); list = null }
        }
        inline(paragraph, line.trim())
      }
    }
  }

  if (account && account.token) showApp()
  else showSignIn()
})()
