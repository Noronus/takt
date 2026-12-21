// Feedback from the app (settings → Feedback): bug reports and feature requests with up to 8 screenshots.
// Each one becomes a folder in DATA/feedback/ that the server owner reads:
//   DATA/feedback/2026-12-21_14-03-12_bug_3f9a1c2e/feedback.json, 1.jpg, 2.jpg, …
// Nothing is sent anywhere else, and the API never lists or returns feedback: any token holder may write, nobody reads.
import { randomBytes } from 'node:crypto'
import { mkdir, readdir, rename, rm, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import type { FastifyInstance } from 'fastify'
import { config } from './config.ts'
import { Limiter } from './security.ts'

export const MAX_IMAGES = 8
const MAX_IMAGE_BYTES = 4 * 1024 * 1024          // per screenshot, decoded (the app sends JPEGs of a few hundred KB)
// 8 × 4 MB as base64 (+1/3) and the text
const BODY_LIMIT = Math.ceil(MAX_IMAGES * MAX_IMAGE_BYTES * 4 / 3) + 64 * 1024
const MAX_ENTRIES = 2000                          // a full folder refuses more instead of filling the disk
const perUser = new Limiter(10, 60 * 60_000)      // feedback per person and hour

const TYPES = { bug: 'Fehler', feature: 'Funktionswunsch' } as const
type FeedbackType = keyof typeof TYPES
// client id: makes a retry after a lost answer harmless (same id = already stored)
const CLIENT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

const dir = () => join(config.dataDir, 'feedback')

/** Short single-line text, or null if missing/too long. Control characters are removed. */
function line(v: unknown, max: number): string | null {
  if (typeof v !== 'string') return null
  const s = v.replace(/[\u0000-\u001f\u007f]+/g, ' ').replace(/ {2,}/g, ' ').trim()
  return s && s.length <= max ? s : null
}
/** Multi-line text: keeps line breaks and tabs, drops other control characters. */
function block(v: unknown, max: number): string | null {
  if (typeof v !== 'string') return null
  const s = v.replace(/\r\n?/g, '\n').replace(/[\u0000-\u0008\u000b-\u001f\u007f]/g, '').trim()
  return s && s.length <= max ? s : null
}

/** The decoded image and its file extension; null if it is not a JPEG or PNG of acceptable size. */
function image(v: unknown): Img | null {
  if (typeof v !== 'string' || v.length > Math.ceil(MAX_IMAGE_BYTES * 4 / 3) + 4 || !/^[A-Za-z0-9+/]*={0,2}$/.test(v)) return null
  const data = Buffer.from(v, 'base64')
  if (data.length < 8 || data.length > MAX_IMAGE_BYTES) return null
  if (data[0] === 0xff && data[1] === 0xd8 && data[2] === 0xff) return { data, ext: 'jpg' }
  if (data.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return { data, ext: 'png' }
  return null
}

// "2026-12-21_14-03-12" in the server's time zone (TZ, Europe/Berlin in the image)
function stamp(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}_${p(d.getHours())}-${p(d.getMinutes())}-${p(d.getSeconds())}`
}

export function registerFeedback(app: FastifyInstance) {
  app.post('/api/v1/feedback', { bodyLimit: BODY_LIMIT }, async (req, reply) => {
    const b = req.body as Record<string, unknown> | null
    if (!b || typeof b !== 'object') return reply.code(400).send({ error: 'ungültig: Inhalt' })
    const type = b.type as FeedbackType
    if (typeof type !== 'string' || !Object.hasOwn(TYPES, type)) return reply.code(400).send({ error: 'ungültig: type' })
    const id = typeof b.id === 'string' && CLIENT_ID.test(b.id) ? b.id.toLowerCase() : null
    if (!id) return reply.code(400).send({ error: 'ungültig: id' })
    const title = line(b.title, 150)
    if (!title) return reply.code(400).send({ error: 'Bitte einen kurzen Titel angeben (höchstens 150 Zeichen)' })
    const text = b.text === undefined || b.text === '' ? '' : block(b.text, 10_000)
    if (text === null) return reply.code(400).send({ error: 'Beschreibung zu lang (höchstens 10 000 Zeichen)' })
    const images = Array.isArray(b.images) ? b.images : b.images === undefined ? [] : null
    if (!images || images.length > MAX_IMAGES) return reply.code(400).send({ error: `höchstens ${MAX_IMAGES} Screenshots` })
    const files = images.map(image)
    const bad = files.findIndex(f => !f)
    if (bad >= 0) return reply.code(400).send({ error: `Screenshot ${bad + 1} ist kein JPEG/PNG oder größer als ${MAX_IMAGE_BYTES >> 20} MB` })
    // what the app knows about itself; free text, only shown to the owner
    const d = (b.device && typeof b.device === 'object' ? b.device : {}) as Record<string, unknown>
    const device = { app: line(d.app, 40), android: line(d.android, 40), model: line(d.model, 80) }

    // the app tried again while the first try is still being written: wait for that one
    // (checked and registered before the first await, so two parallel tries cannot both write)
    for (let running = pending.get(id); running; running = pending.get(id)) {
      const r = await running.catch(() => null)
      if (r === 'stored' || r === 'existed') return { ok: true, id }
    }
    const user = req.user || '?'
    const job = save(id, user, type, files as Img[], { type, typeText: TYPES[type], title, text, from: user, id, device })
    pending.set(id, job)
    let r: Awaited<typeof job>
    try { r = await job } finally { pending.delete(id) }
    if (r === 'limit') return reply.code(429).header('retry-after', String(perUser.retryAfter(user)))
      .send({ error: 'Zu viel Feedback in kurzer Zeit, bitte später nochmal' })
    if (r === 'full') return reply.code(507).send({ error: 'Feedback-Speicher auf dem Server ist voll' })
    return { ok: true, id }
  })
}

const pending = new Map<string, Promise<'stored' | 'existed' | 'limit' | 'full'>>()

async function save(id: string, user: string, type: FeedbackType, files: Img[], entry: Record<string, unknown>) {
  await mkdir(dir(), { recursive: true })
  const existing = await readdir(dir())
  const suffix = `_${id.replace(/-/g, '').slice(0, 12)}`
  // the answer to an earlier try got lost: it is stored already
  if (existing.some(n => n.endsWith(suffix))) return 'existed'
  if (perUser.hit(user)) return 'limit'
  if (existing.length >= MAX_ENTRIES) return 'full'
  const name = `${stamp(new Date())}_${type}${suffix}`
  await store(name, files, { ...entry, at: new Date().toISOString() })
  console.log(`[feedback] ${TYPES[type]} von ${user}: "${String(entry.title).slice(0, 80)}"${files.length ? ` (${files.length} Screenshots)` : ''} → feedback/${name}`)
  return 'stored'
}

type Img = { data: Buffer, ext: 'jpg' | 'png' }

async function store(name: string, files: Img[], entry: Record<string, unknown>) {
  // written into a temporary folder and renamed at the end: the owner never sees a half-written entry
  const tmp = join(dir(), `.tmp-${randomBytes(6).toString('hex')}`)
  try {
    await mkdir(tmp)
    const names = files.map((f, i) => `${i + 1}.${f.ext}`)
    for (const [i, f] of files.entries()) await writeFile(join(tmp, names[i]), f.data)
    await writeFile(join(tmp, 'feedback.json'), JSON.stringify({ ...entry, screenshots: names }, null, 2) + '\n')
    await rename(tmp, join(dir(), name))
  } catch (e) {
    await rm(tmp, { recursive: true, force: true }).catch(() => {})
    throw e
  }
}

/** Leftovers of interrupted writes (server stopped mid-request). */
export async function cleanFeedbackTmp() {
  try {
    for (const n of await readdir(dir())) if (n.startsWith('.tmp-')) await rm(join(dir(), n), { recursive: true, force: true })
  } catch {}
}
