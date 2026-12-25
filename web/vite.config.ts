/// <reference types="vitest/config" />
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import react from '@vitejs/plugin-react'
import { defineConfig, type Plugin } from 'vite'

// Название сервиса лежит в одном файле на весь проект — том же, что читает сервер. Сборка сайта
// подставляет его в тексты (src/brandName.ts), в index.html и в описание значка приложения
const brandFile = fileURLToPath(new URL('../src/main/resources/brand.yaml', import.meta.url))
// Значение читаем так же, как его прочтёт сервер: в кавычках или без, комментарий после # не в счёт
const found = /^\s*brand:\s*(?:"([^"]+)"|'([^']+)'|([^#\n]+?))\s*(?:#.*)?$/m.exec(readFileSync(brandFile, 'utf8'))
const brand = found?.[1] ?? found?.[2] ?? found?.[3]
if (!brand) throw new Error(`В ${brandFile} нет строки «brand: название»`)

/** Описание сайта как приложения на телефоне («Добавить на главный экран»). */
function manifest(name: string): string {
  return JSON.stringify(
    {
      name,
      short_name: name,
      description: 'Знакомства для брака',
      lang: 'ru',
      start_url: '/cabinet',
      display: 'standalone',
      background_color: '#ffffff',
      theme_color: '#ffffff',
      icons: [
        { src: '/icon-192.png', sizes: '192x192', type: 'image/png', purpose: 'any maskable' },
        { src: '/icon-512.png', sizes: '512x512', type: 'image/png', purpose: 'any maskable' },
      ],
    },
    null,
    2,
  )
}

function brandFiles(name: string): Plugin {
  return {
    name: 'brand-files',
    // В index.html название стоит как %BRAND%: заголовок вкладки и описание для поисковиков
    transformIndexHtml: (html) => html.replaceAll('%BRAND%', name),
    // npm run dev: файла на диске нет, отдаём его на лету
    configureServer(server) {
      server.middlewares.use('/site.webmanifest', (_request, response) => {
        response.setHeader('Content-Type', 'application/manifest+json; charset=utf-8')
        response.end(manifest(name))
      })
    },
    generateBundle() {
      this.emitFile({ type: 'asset', fileName: 'site.webmanifest', source: manifest(name) })
    },
  }
}

export default defineConfig({
  plugins: [react(), brandFiles(brand)],
  define: { __BRAND__: JSON.stringify(brand) },
  server: {
    // npm run dev: запросы /api уходят в приложение на 8080, как будет за nginx на сервере
    proxy: { '/api': 'http://localhost:8080' },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test-setup.ts'],
  },
})
