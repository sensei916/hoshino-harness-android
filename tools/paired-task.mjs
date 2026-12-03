#!/usr/bin/env node
import { createCipheriv, createDecipheriv, randomBytes, randomUUID } from 'node:crypto'
import { mkdir, open, writeFile } from 'node:fs/promises'
import { join } from 'node:path'

const header = Buffer.from('HOSHINO1')
const maxPacket = 3 * 1024 * 1024
const maxImage = 2 * 1024 * 1024

async function readBounded(path, max) {
  const file = await open(path, 'r')
  try {
    const bytes = Buffer.alloc(max + 1)
    let used = 0
    while (used < bytes.length) {
      const { bytesRead } = await file.read(bytes, used, bytes.length - used, null)
      if (bytesRead === 0) break
      used += bytesRead
    }
    if (used > max) throw new Error('Input file is too large')
    return bytes.subarray(0, used)
  } finally {
    await file.close()
  }
}

function encrypt(payload, key) {
  const nonce = randomBytes(12)
  const cipher = createCipheriv('aes-256-gcm', key, nonce).setAAD(header)
  return Buffer.concat([header, nonce, cipher.update(JSON.stringify(payload), 'utf8'), cipher.final(), cipher.getAuthTag()])
}

function decrypt(bytes, key) {
  if (bytes.length < 36 || !bytes.subarray(0, 8).equals(header)) throw new Error('Unknown packet format')
  const decipher = createDecipheriv('aes-256-gcm', key, bytes.subarray(8, 20))
  decipher.setAAD(header).setAuthTag(bytes.subarray(-16))
  return JSON.parse(Buffer.concat([decipher.update(bytes.subarray(20, -16)), decipher.final()]).toString('utf8'))
}

async function main() {
  const [command, source, destination, keyFile, extra] = process.argv.slice(2)
  if (!['pack', 'unpack'].includes(command) || !source || !destination || !keyFile || extra) {
    throw new Error('Usage: node tools/paired-task.mjs pack <task.txt> <task.hoshino> <pairing-key-file>\n       node tools/paired-task.mjs unpack <result.hoshino> <new-result-dir> <pairing-key-file>')
  }
  const rawKey = (await readBounded(keyFile, 128)).toString('ascii').trim()
  if (!/^[A-Za-z0-9_-]{43}$/.test(rawKey)) throw new Error('Invalid pairing key')
  const key = Buffer.from(rawKey, 'base64url')
  try {
    if (command === 'pack') {
      const task = (await readBounded(source, 32_000)).toString('utf8').trim()
      if (task.length === 0 || task.length > 8_000) throw new Error('Task must be 1 to 8,000 characters')
      const id = randomUUID()
      const payload = { kind: 'task', id, text: task, expiresAt: Date.now() + 60 * 60 * 1000 }
      await writeFile(destination, encrypt(payload, key), { mode: 0o600, flag: 'wx' })
      process.stdout.write(`${id}\n`)
      return
    }
    const result = decrypt(await readBounded(source, maxPacket), key)
    if (result.kind !== 'result' || typeof result.id !== 'string' ||
        !/^[0-9a-f-]{36}$/.test(result.id) || typeof result.text !== 'string' || result.text.length > 60_000) {
      throw new Error('Packet is not a valid result')
    }
    let outputImage
    if (result.image) {
      const extensions = new Map([['image/png', 'png'], ['image/jpeg', 'jpg'], ['image/webp', 'webp']])
      const ext = extensions.get(result.image.mime)
      if (!ext || typeof result.image.data !== 'string') throw new Error('Unsupported image format')
      const image = Buffer.from(result.image.data, 'base64')
      if (!image.length || image.length > maxImage || image.toString('base64') !== result.image.data) {
        throw new Error('Invalid result image')
      }
      outputImage = { filename: `image.${ext}`, image }
    }
    await mkdir(destination, { mode: 0o700 })
    await writeFile(join(destination, 'result.txt'), result.text, { mode: 0o600, flag: 'wx' })
    if (outputImage) await writeFile(join(destination, outputImage.filename), outputImage.image, { mode: 0o600, flag: 'wx' })
    process.stdout.write(`${result.id}\n`)
  } finally {
    key.fill(0)
  }
}

main().catch((failure) => {
  process.stderr.write(`${failure.message}\n`)
  process.exitCode = 1
})
