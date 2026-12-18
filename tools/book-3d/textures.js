import * as T from 'three'

function paper(w, h, paint) {
  const c = document.createElement('canvas')
  c.width = w
  c.height = h
  const g = c.getContext('2d')
  paint(g)
  const t = new T.CanvasTexture(c)
  t.colorSpace = T.SRGBColorSpace
  t.anisotropy = 4
  return t
}

export function cover(color, title, author, seed) {
  return paper(768, 1152, (g) => {
    let n = seed
    const random = () => (n = (n * 16807) % 2147483647) / 2147483647
    g.fillStyle = color
    g.fillRect(0, 0, 768, 1152)
    for (let i = 0; i < 95000; i++) {
      g.fillStyle = random() > 0.5 ? '#ffffff0d' : '#00000012'
      g.fillRect(random() * 768, random() * 1152, 1.3, 2)
    }
    g.translate(398, 0)
    g.strokeStyle = g.fillStyle = '#edcd90'
    g.lineWidth = 3
    g.strokeRect(-326, 55, 652, 1042)
    g.lineWidth = 1
    g.strokeRect(-316, 65, 632, 1022)
    g.textAlign = 'center'
    g.font = '28px Georgia'
    g.fillText(author, 0, 152)
    g.font = 'bold 72px Georgia'
    title
      .split('|')
      .forEach((line, i) => g.fillText(line, 0, 273 + i * 81, 560))
    g.save()
    g.translate(0, 678)
    for (let r of [247, 235, 152, 91]) {
      g.beginPath()
      g.arc(0, 0, r, 0, 7)
      g.stroke()
    }
    for (let i = 0; i < 96; i++) {
      g.rotate(Math.PI / 48)
      g.fillRect(-1, 197, 2, i % 4 ? 30 : 49)
    }
    g.beginPath()
    g.arc(0, -29, 78, 0, 7)
    g.fill()
    g.beginPath()
    g.arc(0, 0, 234, 0, 7)
    g.clip()
    for (let j = 0; j < 5; j++) {
      g.beginPath()
      g.moveTo(-245, 250)
      for (let x = -245; x <= 245; x += 5) {
        g.lineTo(
          x,
          6 +
            j * 42 +
            45 * Math.sin(x / 70 + seed * j) +
            15 * Math.sin(x / 21 + j) +
            random() * 8,
        )
      }
      g.lineTo(245, 250)
      g.fillStyle = color
      g.fill()
      g.lineWidth = 3
      g.stroke()
    }
    g.restore()
    g.font = '23px Georgia'
    g.fillText('Б И Б Л И О Т Е К А    •    М Т', 0, 1028)
    g.translate(-398, 0)
    const shade = g.createLinearGradient(0, 0, 65, 0)
    for (const [x, c] of [
      [0, '#0007'],
      [0.22, '#fff2'],
      [0.52, '#0006'],
      [0.68, '#fff1'],
      [1, '#0000'],
    ])
      shade.addColorStop(x, c)
    g.fillStyle = shade
    g.fillRect(0, 0, 65, 1152)
  })
}

export function leaf(left) {
  return paper(768, 1152, (g) => {
    g.fillStyle = '#fff7e2'
    g.fillRect(0, 0, 768, 1152)
    g.fillStyle = '#796349'
    g.textAlign = 'center'
    g.font = '17px Georgia'
    g.fillText(
      left ? 'М А Р И Я   В Е Т Р О В А' : 'С Е В Е Р Н Ы Й   С В Е Т',
      384,
      65,
    )
    g.fillRect(85, 89, 598, 1)
    g.textAlign = 'left'
    g.font = '23px Georgia'
    g.fillStyle = '#433828'
    const lines = (
      left
        ? 'К утру ветер стих. В бухте ещё лежал туман,|и только по звону цепей у причала можно было|угадать, что почтовый катер уже вернулся.|    Я спустилась к воде. На последней ступеньке|сидел смотритель маяка. Рядом с ним стояла|маленькая жестяная коробка с письмами.|    — Это вам, — сказал он и подвинул коробку.|    На крышке белой краской были выведены|две цифры. Я узнала почерк отца.'
        : 'За проливом медленно светлело. Над водой|проступила тонкая полоска дальнего берега.|В первый раз за долгую зиму я увидела дома|на острове и белую башню на самом краю.|    Там, под крышей, в круглой комнате с тремя|окнами, всё ещё хранились наши летние карты.|Я развернула первое письмо. Внутри оказался|лист плотной бумаги, сложенный вчетверо.|На сгибе синела крошечная звезда.'
    ).split('|')
    lines.forEach((s, i) => g.fillText(s, 85, 155 + i * 38, 598))
    g.fillStyle = '#a97b40'
    g.textAlign = 'center'
    g.fillText('─   ✦   ─', 384, 541)
    g.fillStyle = '#433828'
    g.textAlign = 'left'
    const end = (
      left
        ? 'Внутри пахло солью и сухими травами. Все|конверты лежали по порядку, от самых новых|до пожелтевших, почти прозрачных от времени.|    — Когда отходит паром? — спросила я.|    Смотритель взглянул на часы и улыбнулся.|    — Как только увидим противоположный берег.|    Мы сидели молча. Где-то совсем близко|скрипели на волнах деревянные борта лодок.|За спиной просыпался город. Открывались|ставни, в пекарне звенели противни.'
        : 'Это была карта. От старого причала к маяку|тянулась пунктирная линия. Дальше она шла|вдоль берега, огибала сосны и обрывалась|у самой высокой точки на острове.|    «Приходи сюда, когда зажгут фонарь».|    Я сложила письмо и поднялась. Из тумана|показался нос парома. Смотритель отвязал|мокрый канат и кивнул мне с причала.|    Мы отошли так тихо, что я заметила это,|лишь когда берег остался далеко позади.'
    ).split('|')
    end.forEach((s, i) => g.fillText(s, 85, 618 + i * 38, 598))
    const fade = g.createLinearGradient(left ? 768 : 0, 0, left ? 620 : 148, 0)
    fade.addColorStop(0, '#40200090')
    fade.addColorStop(1, '#40200000')
    g.fillStyle = fade
    g.fillRect(0, 0, 768, 1152)
  })
}

export function edge() {
  return paper(64, 64, (g) => {
    g.fillStyle = '#f9efd6'
    g.fillRect(0, 0, 64, 64)
    g.fillStyle = '#ad9676'
    for (let i = 0; i < 64; i += 8) g.fillRect(0, i, 64, 1)
  })
}
