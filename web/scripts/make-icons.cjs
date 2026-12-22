// Значки сайта в PNG из того же рисунка, что и favicon.svg: для экрана «Домой» на телефоне.
// Запуск: node scripts/make-icons.cjs (нужен Playwright с Chromium; в сборку сайта не входит).
const { chromium } = require('playwright')
const path = require('node:path')

const mark =
  '<g transform="translate(8 8)" fill="none" stroke="#fbf7f0" stroke-linecap="round">' +
  '<circle cx="24" cy="24" r="21" stroke-width="2.8"/>' +
  '<path stroke-width="2.2" d="M24 3.5v41M15.5 5.2Q9.5 24 15.5 42.8M32.5 5.2Q38.5 24 32.5 42.8' +
  'M3.5 24h41M5.2 15.5Q24 9.5 42.8 15.5M5.2 32.5Q24 38.5 42.8 32.5"/></g>'
// Без скруглений: углы каждая система обрезает сама (maskable). Знак — в безопасной середине.
const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><rect width="64" height="64" fill="#7b1e2b"/>${mark}</svg>`

;(async () => {
  const browser = await chromium.launch()
  for (const [name, size] of [['apple-touch-icon', 180], ['icon-192', 192], ['icon-512', 512]]) {
    const page = await browser.newPage({ viewport: { width: size, height: size } })
    await page.setContent(`<body style="margin:0">${svg.replace('<svg ', `<svg width="${size}" height="${size}" `)}</body>`)
    await page.screenshot({ path: path.join(__dirname, '..', 'public', `${name}.png`) })
    await page.close()
  }
  await browser.close()
})()
