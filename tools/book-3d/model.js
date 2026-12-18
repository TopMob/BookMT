import * as T from 'three'
import { leaf, edge } from './textures.js'

const count = 16,
  segments = 20,
  width = 0.136,
  depth = 0.024
const { sin, cos, PI } = Math
export function smooth(t) {
  t = T.MathUtils.clamp(t, 0, 1)
  return t * t * (3 - 2 * t)
}
const material = (map) => new T.MeshStandardMaterial({ map, roughness: 0.88 })

function packet(index, materials) {
  const geometry = new T.BoxGeometry(
    width,
    (depth / count) * 0.99,
    0.203,
    segments,
    1,
    1,
  )
  geometry.translate(width / 2, 0, 0)
  const { position, uv } = geometry.attributes
  const indices = []
  for (let i = 0; i < position.count; i++) {
    indices.push(1 + Math.round((position.getX(i) * segments) / width), 0, 0, 0)
    if (i >= 4 && i < 8) uv.setXY(i, uv.getY(i), uv.getX(i))
    if (i >= 8 + (segments + 1) * 2 && i < 8 + (segments + 1) * 4)
      uv.setXY(i, 1 - uv.getX(i), 1 - uv.getY(i))
  }
  geometry.setAttribute('skinIndex', new T.Uint16BufferAttribute(indices, 4))
  geometry.setAttribute(
    'skinWeight',
    new T.Float32BufferAttribute(
      indices.map((_, i) => +(i % 4 === 0)),
      4,
    ),
  )
  const mesh = new T.SkinnedMesh(geometry, materials)
  mesh.name = 'Paper_' + index
  mesh.castShadow = mesh.receiveShadow = true
  mesh.frustumCulled = false
  const root = new T.Bone()
  root.name = 'Root_' + index
  mesh.add(root)
  const joints = Array.from({ length: segments + 1 }, (_, i) => {
    const joint = new T.Bone()
    joint.name = 'Fold_' + index + '_' + i
    joint.position.x = (i * width) / segments
    root.add(joint)
    return joint
  })
  mesh.updateMatrixWorld(true)
  mesh.bind(new T.Skeleton([root, ...joints]))
  return { mesh, joints }
}

export function assemble(binding, texture) {
  const book = new T.Group()
  book.name = 'Book'
  const front = binding.getObjectByName('Front')
  const spine = binding.getObjectByName('Spine')
  binding.traverse((o) => {
    if (o.isMesh) o.castShadow = o.receiveShadow = true
  })
  book.add(binding)
  const art = new T.Mesh(new T.PlaneGeometry(0.1374, 0.2074), material(texture))
  art.name = 'CoverArt'
  art.rotation.x = -PI / 2
  art.position.set(0.07, 0.00363, 0)
  front.add(art)
  const lining = new T.Mesh(
    new T.PlaneGeometry(0.136, 0.203),
    new T.MeshStandardMaterial({ color: 0xe9d9b6 }),
  )
  lining.rotation.x = PI / 2
  lining.position.set(0.07, -0.00003, 0)
  front.add(lining)
  const backLining = lining.clone()
  backLining.rotation.x = -PI / 2
  backLining.position.y = 0.00003
  binding.getObjectByName('Back').add(backLining)
  const right = leaf(false),
    left = leaf(true),
    cut = material(edge())
  const materials = [cut, cut, material(right), material(left), cut, cut]
  const packets = Array.from({ length: count }, (_, i) =>
    packet(i, [...materials]),
  )
  packets.forEach((p) => book.add(p.mesh))
  const animated = [front, spine, ...packets.flatMap((p) => p.joints)]
  const otherRight = material(leaf(false)),
    otherLeft = material(leaf(true))
  function numbers(page, target) {
    packets.forEach(({ mesh }, i) => {
      mesh.material[2] = i === target ? materials[2] : otherRight
      mesh.material[3] = i === target - 1 ? materials[3] : otherLeft
    })
    const even = page - (page % 2)
    for (const [map, num] of [
      [left, even],
      [right, even + 1],
    ]) {
      const g = map.image.getContext('2d')
      g.fillStyle = '#fff7e2'
      g.fillRect(300, 1040, 168, 80)
      g.fillStyle = '#65513b'
      g.font = '26px Georgia'
      g.textAlign = 'center'
      if (num <= 320 && num > 0) g.fillText(String(num), 384, 1090)
      map.needsUpdate = true
    }
  }
  function pose(t, target) {
    const angle = PI * smooth((t - 0.12) / 0.47)
    const s = angle / 2
    front.position.set(-depth * sin(s), depth * cos(s), 0)
    front.rotation.z = angle
    spine.rotation.z = s
    for (let i = 0; i < count; i++) {
      const d = depth * (1 - (i + 0.5) / count)
      const f =
        smooth((t - 0.34 - (0.38 * i) / count) / 0.28) * smooth(target - i)
      const a = f * PI
      const x0 = -d * sin(s),
        y0 = d * cos(s)
      const x1 = -depth * f * sin(s),
        y1 = d + (depth - 2 * d) * f
      const shape = (u) => {
        const blend = smooth(u / 0.042)
        const bend = 0.42 * sin(a) * (1 - u / width)
        return [
          u * cos(a + bend) + x0 + (x1 - x0) * blend,
          u * sin(a + bend) +
            y0 +
            (y1 - y0) * blend +
            0.006 * sin(s) * sin((PI * u) / width),
        ]
      }
      packets[i].joints.forEach((joint, j) => {
        const u = (width * j) / segments
        const [x, y] = shape(u)
        const [nx, ny] = shape(u + 0.0001)
        joint.position.set(x, y, 0)
        const tangent = Math.atan2(ny - y, nx - x)
        joint.rotation.z = tangent < -PI / 2 ? tangent + 2 * PI : tangent
      })
    }
  }
  return { book, art, pose, numbers, animated }
}

export function clips(model, target) {
  const times = Array.from({ length: 49 }, (_, i) => i / 24)
  const frames = times.map((time) => {
    model.pose(time / 2, target)
    return model.animated.map((o) => [
      o.position.toArray(),
      o.quaternion.toArray(),
    ])
  })
  function clip(name, sequence) {
    const tracks = model.animated.flatMap((o, i) => [
      new T.VectorKeyframeTrack(
        o.name + '.position',
        times,
        sequence.flatMap((frame) => frame[i][0]),
      ),
      new T.QuaternionKeyframeTrack(
        o.name + '.quaternion',
        times,
        sequence.flatMap((frame) => frame[i][1]),
      ),
    ])
    return new T.AnimationClip(name, 2, tracks)
  }
  const open = clip('Open', frames)
  const close = clip('Close', frames.reverse())
  model.pose(0, target)
  return [open, close]
}
