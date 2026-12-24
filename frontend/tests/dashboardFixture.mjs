import assert from 'node:assert/strict'

// Start at the real entry point. For parameterized targets (e.g. a specific IDE
// run), supply the same in-app link a message or a project would render.
export async function openTab(page, target) {
  const url = new URL(target, page.url())
  const href = url.hash
  url.hash = '/'
  if (page.url() !== url.href) await page.goto(url.href)
  const win = page.locator('[data-internal-window]').first()
  if (!await win.count()) {
    const sidebar = page.locator('.sl-agents__dashboard')
    await sidebar.waitFor({ state: 'attached' })
    await sidebar.evaluate(button => button.click())
    await win.waitFor()
  } else if (href === '#/dashboard') {
    await win.getByRole('button', { name: 'Dashboard 主页', exact: true }).click()
  }
  if (href !== '#/dashboard') {
    await win.evaluate((root, href) => {
      const existing = [...root.querySelectorAll('a')].find(a => a.getAttribute('href') === href)
      if (existing) return existing.click()
      const link = document.createElement('a')
      link.href = href
      root.append(link)
      link.click()
      link.remove()
    }, href)
  }
  assert.equal(page.url(), url.href)
}

export async function reloadTab(page, href) {
  await page.reload()
  await openTab(page, href)
}
