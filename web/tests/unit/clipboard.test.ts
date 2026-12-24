import { afterEach, describe, expect, it, vi } from 'vitest'
import { copyText } from '~/lib/clipboard'

/** Takes a promise, as the real one does. */
class Item {
  constructor(readonly parts: Record<string, Promise<Blob>>) {}
}
const device = (clipboard: object | undefined) => vi.stubGlobal('navigator', { clipboard })
afterEach(() => vi.unstubAllGlobals())

describe('copying', () => {
  it('asks the browser at once, also for a text that is still on its way', async () => {
    let copied: string | null = null
    const write = vi.fn(async ([item]: Item[]) => void (copied = await (await item!.parts['text/plain']!).text()))
    vi.stubGlobal('ClipboardItem', Item)
    device({ write })
    let arrive!: (text: string) => void
    const done = copyText(new Promise<string>((resolve) => (arrive = resolve)))
    // Later than this, Safari takes it for something the page does by itself.
    expect(write).toHaveBeenCalledTimes(1)
    arrive('https://odyssey.example/p/TEFMWCXEPR')
    expect(await done).toBe(true)
    expect(copied).toBe('https://odyssey.example/p/TEFMWCXEPR')
  })

  it('takes the older way where there is no other', async () => {
    const writeText = vi.fn(async () => {})
    device({ writeText })
    expect(await copyText('words')).toBe(true)
    expect(writeText).toHaveBeenCalledWith('words')
  })

  it('and when the newer one is refused', async () => {
    const writeText = vi.fn(async () => {})
    vi.stubGlobal('ClipboardItem', Item)
    device({ write: async () => { throw new DOMException('no', 'NotAllowedError') }, writeText })
    expect(await copyText(Promise.resolve('words'))).toBe(true)
    expect(writeText).toHaveBeenCalledWith('words')
  })

  it('says so when the browser refuses, has no clipboard, or there is nothing to copy', async () => {
    device({ writeText: async () => { throw new DOMException('no', 'NotAllowedError') } })
    expect(await copyText('words')).toBe(false)
    device(undefined)
    expect(await copyText('words')).toBe(false)
    const writeText = vi.fn(async () => {})
    device({ writeText })
    expect(await copyText(Promise.reject(new Error('no link')))).toBe(false)
    expect(writeText).not.toHaveBeenCalled()
  })
})
