import assert from 'node:assert/strict'
import test from 'node:test'
import { assertServiceSocket, socketProtocols } from '../src/api/pageAccess.js'

test('websocket uses the fixed legado protocol', () => {
  assert.deepEqual(socketProtocols(), ['legado'])
})

test('only the service socket at the next port can be used', () => {
  const page = new URL('http://localhost:9527/')
  assertServiceSocket(new URL('ws://localhost:9528/searchBook'), page)
  assertServiceSocket(new URL('wss://example.org:444/rssSourceDebug'), new URL('https://example.org'))
  for (const endpoint of [
    'ws://localhost:9527/',
    'ws://localhost:9529/',
    'wss://localhost:9528/',
    'ws://other:9528/',
    'ws://user@localhost:9528/',
  ]) {
    assert.throws(() => assertServiceSocket(new URL(endpoint), page))
  }
})
