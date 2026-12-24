import { memo } from 'react'
import qrcode from 'qrcode-generator'

/**
 * QR-код из текста. Рисуется прямо в браузере: ключ второго шага входа нельзя отдавать
 * сторонним сервисам, которые «делают QR по ссылке».
 *
 * memo: пока текст и подпись прежние, код заново не считается. Он стоит на одном экране с полем
 * для шести цифр и без memo пересчитывался бы на каждую введённую цифру.
 *
 * Экспорт по умолчанию — для lazy(): панель подгружает этот файл (а с ним и библиотеку, которая
 * строит код) отдельным куском и только когда код нужно показать. Это бывает один раз на менеджера.
 */
export default memo(function QrCode({ text, label }: { text: string; label: string }) {
  const code = qrcode(0, 'M')
  code.addData(text)
  code.make()
  const size = code.getModuleCount()
  // Каждый тёмный квадратик — кусочек одной общей линии: так картинка остаётся лёгкой
  let path = ''
  for (let row = 0; row < size; row++) {
    for (let column = 0; column < size; column++) {
      if (code.isDark(row, column)) path += `M${column} ${row}h1v1h-1z`
    }
  }
  // Белые поля в 4 квадратика вокруг — без них камера код не узнаёт
  const margin = 4
  return (
    <svg
      className="qr"
      role="img"
      aria-label={label}
      viewBox={`${-margin} ${-margin} ${size + margin * 2} ${size + margin * 2}`}
      shapeRendering="crispEdges"
    >
      <rect x={-margin} y={-margin} width={size + margin * 2} height={size + margin * 2} fill="#fff" />
      <path d={path} fill="#000" />
    </svg>
  )
})
