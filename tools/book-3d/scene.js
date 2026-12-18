import * as T from 'three'
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js'
import { GLTFExporter } from 'three/addons/exporters/GLTFExporter.js'
import binding from './binding.glb'
import { cover } from './textures.js'
import { assemble, clips, smooth } from './model.js'

const get = (id) => document.getElementById(id)
const canvas = document.querySelector('canvas'),
  shelf = get('shelf'),
  page = get('page')
const action = get('action'),
  skip = get('skip'),
  save = get('save')
const reduced = matchMedia('(prefers-reduced-motion: reduce)')
const renderer = new T.WebGLRenderer({ canvas, alpha: true, antialias: true })
renderer.shadowMap.enabled = true
renderer.shadowMap.type = T.PCFSoftShadowMap
const scene = new T.Scene(),
  camera = new T.PerspectiveCamera(29, 1, 0.01, 4)
const light = new T.DirectionalLight(0xffefd9, 2.1)
light.position.set(-0.23, 0.52, -0.22)
light.castShadow = true
Object.assign(light.shadow.camera, {
  left: -0.25,
  right: 0.25,
  top: 0.25,
  bottom: -0.25,
  near: 0.01,
  far: 1.2,
})
light.shadow.mapSize.set(1024, 1024)
light.shadow.normalBias = 0.00035
light.shadow.bias = -0.00015
scene.add(light, new T.HemisphereLight(0xfffaff, 0xe3c7ac, 1.3))
const ground = new T.Mesh(
  new T.PlaneGeometry(2, 2),
  new T.ShadowMaterial({ opacity: 0.45 }),
)
ground.rotation.x = -Math.PI / 2
ground.position.y = -0.004
ground.receiveShadow = true
scene.add(ground)
const titles = [
  ['#53435b', 'ЗИМНИЙ|САД', 'Ирина Лесная', 8],
  ['#833c2e', 'ТИХАЯ|ГАВАНЬ', 'Лев Волгин', 3],
  ['#10474a', 'СЕВЕРНЫЙ|СВЕТ', 'Мария Ветрова', 4],
  ['#364769', 'КРАЙ|НЕБА', 'Михаил Речин', 6],
  ['#6a5029', 'ДОРОГА|НА ЮГ', 'Анна Мостова', 9],
]
for (const [i, args] of titles.entries()) {
  const img = new Image()
  if (i === 2) img.style.visibility = 'hidden'
  else img.src = cover(...args).image.toDataURL()
  shelf.append(img)
}
async function start() {
  const model = assemble(
    (await new GLTFLoader().parseAsync(binding.buffer, '')).scene,
    cover(...titles[2]),
  )
  scene.add(model.book)
  let t = 0,
    goal = 0,
    frame = 0,
    last = 0,
    target = 0,
    turned = 0
  function draw() {
    const w = canvas.clientWidth,
      h = canvas.clientHeight
    const lift = smooth(t / 0.48)
    const open = smooth((t - 0.12) / 0.47)
    const start = Math.min(h * 0.56, w * 0.45)
    const end = Math.min(h * 0.76, w * 0.62)
    const fan = smooth((t - 0.12) / 0.2) * (1 - smooth((t - 0.76) / 0.22))
    const size = T.MathUtils.lerp(start, end, lift) * (1 - 0.285 * fan)
    camera.setViewOffset(w, h, 0, -size * 0.103 * fan, w, h)
    const distance =
      (0.21 * h) / (size * 2 * Math.tan((camera.fov * Math.PI) / 360))
    const tilt = 0.07 + 0.32 * Math.sin(t * Math.PI) + 0.12 * lift
    camera.position.set(
      0.13 * Math.sin(t * Math.PI) * distance,
      distance * Math.cos(tilt),
      distance * Math.sin(tilt),
    )
    camera.lookAt(0, 0, 0)
    model.book.position.x = T.MathUtils.lerp(-0.07, 0.012, open)
    model.book.rotation.y = -0.075 * Math.sin(Math.PI * t)
    model.pose(t, turned)
    shelf.style.opacity = 1 - smooth(t / 0.32)
    ground.material.opacity = 0.45 + 0.24 * lift
    renderer.render(scene, camera)
    skip.hidden = t === goal && turned === target
    canvas.style.cursor = t === 0 ? 'pointer' : 'default'
  }
  function resize() {
    const w = canvas.clientWidth,
      h = canvas.clientHeight
    const size = Math.min(h * 0.56, w * 0.45)
    shelf.style.bottom = (h - size) / 2 - 8 + 'px'
    for (const img of shelf.children) {
      img.style.height = size + 'px'
      img.style.width = (size * 2) / 3 + 'px'
      img.style.flex = 'none'
    }
    renderer.setPixelRatio(Math.min(2, devicePixelRatio))
    renderer.setSize(w, h, false)
    camera.aspect = w / h
    camera.updateProjectionMatrix()
    draw()
  }
  function tick(now) {
    const elapsed = Math.max(0, now - last)
    turned +=
      Math.sign(target - turned) *
      Math.min(elapsed / 55, Math.abs(target - turned))
    const step = elapsed / (goal ? 2200 : 1700)
    last = now
    t += Math.sign(goal - t) * Math.min(step, Math.abs(goal - t))
    if (reduced.matches) {
      t = goal
      turned = target
    }
    draw()
    frame = t === goal && target === turned ? 0 : requestAnimationFrame(tick)
  }
  function toggle() {
    goal = 1 - goal
    action.textContent = goal ? 'Закрыть книгу' : 'Открыть книгу'
    last = performance.now()
    if (!frame) tick(last)
  }
  skip.onclick = () => {
    t = goal
    turned = target
    draw()
  }
  action.onclick = toggle
  canvas.onclick = () => {
    if (!t) toggle()
  }
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && goal) toggle()
  })
  page.oninput = () => {
    const n = Number(page.value)
    target =
      n === 1
        ? 0
        : n === 320
          ? 16
          : T.MathUtils.clamp(Math.round(Math.floor(n / 2) / 10), 1, 15)
    document.querySelector('output').value = n + ' / 320'
    model.numbers(n, target)
    if (t === 0 || reduced.matches) turned = target
    if (!frame) {
      last = performance.now()
      tick(last)
    }
  }
  get('cover').onclick = () => get('file').click()
  get('file').onchange = async (e) => {
    const file = e.target.files[0]
    if (!file) return
    try {
      if (file.size > 16777216) throw Error()
      const image = await createImageBitmap(file, {
        resizeWidth: 768,
        resizeHeight: 1152,
      })
      const g = model.art.material.map.image.getContext('2d')
      g.drawImage(image, 0, 0)
      image.close()
      model.art.material.map.needsUpdate = true
      draw()
    } catch {
      alert('Выберите изображение PNG, WebP или JPEG до 16 МБ.')
    }
  }
  save.onclick = async () => {
    save.disabled = true
    try {
      const exported = assemble(
        (await new GLTFLoader().parseAsync(binding.buffer, '')).scene,
        model.art.material.map,
      )
      exported.numbers(Number(page.value), target)
      const animations = clips(exported, target)
      exported.book.updateMatrixWorld(true)
      const data = await new GLTFExporter().parseAsync(exported.book, {
        binary: true,
        animations,
      })
      const a = document.createElement('a')
      a.href = URL.createObjectURL(
        new Blob([data], { type: 'model/gltf-binary' }),
      )
      a.download = 'BookMT.glb'
      a.click()
      setTimeout(() => URL.revokeObjectURL(a.href), 10000)
    } catch (error) {
      console.error(error)
      alert('Ошибка экспорта GLB')
    } finally {
      save.disabled = false
      draw()
    }
  }
  new ResizeObserver(resize).observe(canvas)
  resize()
  page.oninput()
}
start()
