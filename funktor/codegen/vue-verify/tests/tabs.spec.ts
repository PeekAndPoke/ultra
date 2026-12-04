/**
 * One component test per collector tab, each against a REAL recorded slice.
 *
 * `record-slim.json` is the request `InsightsRecordingSpec` records (lifecycle-hooks, as a superuser, on
 * the recording host); `record-vault.json` adds queries on both backends. Expectations are read from the
 * same data where they can be, so the test checks the rendering rather than restating the fixture.
 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import AppConfigTab from '../src/funktorsdk/insights/AppConfigTab.vue'
import KontainerTab from '../src/funktorsdk/insights/KontainerTab.vue'
import LogTab from '../src/funktorsdk/insights/LogTab.vue'
import RequestTab from '../src/funktorsdk/insights/RequestTab.vue'
import ResponseTab from '../src/funktorsdk/insights/ResponseTab.vue'
import RoutingTab from '../src/funktorsdk/insights/RoutingTab.vue'
import RuntimeTab from '../src/funktorsdk/insights/RuntimeTab.vue'
import UserTab from '../src/funktorsdk/insights/UserTab.vue'
import VaultTab from '../src/funktorsdk/insights/VaultTab.vue'
import { FK_REDACTED } from '../src/funktorsdk/ui/types.ts'
import { mount, recorded, sliceOf } from './support.ts'
import type { Mounted } from './support.ts'

// The graphs are not this file's subject; keep the canvas library out of it.
vi.mock('vis-network/standalone', () => ({ Network: class {} }))

let mounted: Mounted | null = null

afterEach(() => {
    mounted?.unmount()
    mounted = null
})

async function render(component: object, data: unknown): Promise<HTMLElement> {
    mounted = await mount(component, { data })
    return mounted.host
}

/** The text of the `<dd>` next to the `<dt>` reading [key] in a FactList. */
function fact(host: HTMLElement, key: string): string | undefined {
    const term = [...host.querySelectorAll('dt')].find((it) => it.textContent?.trim() === key)
    return term?.nextElementSibling?.textContent?.trim()
}

function rawTreeOnly(host: HTMLElement): boolean {
    return host.querySelector('.fk-json') !== null && host.querySelector('.fk-section') === null
}

describe('request', () => {
    it('shows the method, the composed URL and every header, the credential one redacted', async () => {
        const slice = sliceOf(recorded.slim(), 'request')
        const host = await render(RequestTab, slice)

        expect(fact(host, 'Method')).toBe(slice.method.value)
        expect(fact(host, 'URL')).toBe(`${slice.scheme}://${slice.host}:${slice.port}${slice.uri}`)

        for (const name of Object.keys(slice.headers)) expect(host.textContent).toContain(name)
        expect(slice.headers.Authorization).toEqual([FK_REDACTED])
        expect(host.textContent).toContain(FK_REDACTED)
    })
})

describe('response', () => {
    it('shows the status with its reason phrase, and the headers', async () => {
        const slice = sliceOf(recorded.slim(), 'response')
        const host = await render(ResponseTab, slice)

        expect(fact(host, 'Status')).toBe(`${slice.status.value} ${slice.status.description}`)
        for (const [name, values] of Object.entries(slice.headers as Record<string, string[]>)) {
            expect(host.textContent).toContain(name)
            expect(host.textContent).toContain(values[0])
        }
    })
})

describe('user', () => {
    it('shows who made the request, its kind from the discriminator, and superuser', async () => {
        const slice = sliceOf(recorded.slim(), 'user')
        const host = await render(UserTab, slice)

        expect(fact(host, 'User id')).toBe(slice.user.userId)
        expect(fact(host, 'Email')).toBe(slice.user.email)
        expect(fact(host, 'Kind')).toBe(slice.user._type)
        expect(fact(host, 'Superuser')).toBe('yes')
    })
})

describe('routing', () => {
    it('shows the resolve trace verbatim in a pre', async () => {
        const slice = sliceOf(recorded.slim(), 'routing')
        const host = await render(RoutingTab, slice)

        expect(host.querySelector('pre')?.textContent).toBe(slice.trace)
    })
})

describe('log', () => {
    it('says so when the request logged nothing', async () => {
        const slice = sliceOf(recorded.slim(), 'log')
        expect(slice.entries).toEqual([])

        const host = await render(LogTab, slice)

        expect(host.textContent).toContain('No log entries')
    })

    it('shows each recorded line in a pre, toned by level', async () => {
        const slice = sliceOf(recorded.vault(), 'log')
        expect(slice.entries.map((entry: { level: string }) => entry.level)).toEqual(['INFO', 'WARNING'])

        const host = await render(LogTab, slice)

        expect([...host.querySelectorAll('pre')].map((pre) => pre.textContent)).toEqual(
            slice.entries.map((entry: { text: string }) => entry.text),
        )
        expect([...host.querySelectorAll('.fk-log-entry .fk-label')].map((label) => label.className)).toEqual([
            'fk-label fk-label--ok',
            'fk-label fk-label--warn',
        ])
    })
})

describe('runtime', () => {
    it('shows the seven cells and the system properties', async () => {
        const slice = sliceOf(recorded.slim(), 'runtime')
        const host = await render(RuntimeTab, slice)

        const cells = [...host.querySelectorAll('.fk-strip__cell')]
        expect(cells).toHaveLength(7)
        expect(host.textContent).toContain(slice.jvmVersion)
        expect(host.textContent).toContain(`${Math.round(slice.maxMem / (1024 * 1024))} MB`)
        for (const name of Object.keys(slice.systemProperties)) expect(host.textContent).toContain(name)
    })
})

describe('vault', () => {
    it('says no queries ran when profiling recorded none', async () => {
        const host = await render(VaultTab, sliceOf(recorded.slim(), 'vault'))

        expect(host.textContent).toContain('No database queries ran for this request')
    })

    it('shows one card per query with its placeholder text, on BOTH backends', async () => {
        const slice = sliceOf(recorded.vault(), 'vault')
        const host = await render(VaultTab, slice)

        const cards = [...host.querySelectorAll('.fk-query')]
        expect(cards).toHaveLength(slice.entries.length)

        const languages = slice.entries.map((entry: { queryLanguage: string }) => entry.queryLanguage)
        expect(languages).toEqual(expect.arrayContaining(['aql', 'mongo-bound']))

        // Mongo's text used to be dropped because it inlined the values; it is placeholders now (S1).
        const texts = [...host.querySelectorAll('pre')].map((pre) => pre.textContent)
        for (const entry of slice.entries) expect(texts).toContain(entry.query)
        expect(texts.join('\n')).toContain('"token": "@p1:string"')
    })

    it('the explain time is shown apart, not in the total: in the strip and each query (ULTRA-00375)', async () => {
        const slice = sliceOf(recorded.vault(), 'vault')
        const host = await render(VaultTab, slice)
        const hints = [...host.querySelectorAll('.fk-strip__cell')]
            .filter((cell) => cell.querySelector('.fk-strip__label')?.textContent === 'Explain')
            .map((cell) => cell.querySelector('.fk-strip__hint')?.textContent)

        expect(hints).toEqual(Array(slice.entries.length + 1).fill('not in the total'))
    })

    it('a total is the four sequential parts, also for a record whose stored total includes the explain (ULTRA-00375)', async () => {
        // Inline, not the recorded fixture, which a refresh regenerates. Kraft's twin: `oldVaultSlice` in InsightsPagesSpec
        const slice = {
            entries: [{
                connection: 'arango', count: 1, totalCount: null, queryLanguage: 'aql', varsCount: 1, valuesWithheld: false,
                query: 'FOR p IN sessions FILTER p.token == @v_1 RETURN p',
                totalNs: 43696774,
                measureQuery: { totalNs: 1204119, count: 1 },
                measureIterator: { totalNs: 0, count: 0 },
                measureSerializer: { totalNs: 0, count: 0 },
                measureDeserializer: { totalNs: 46969, count: 1 },
                measureExplain: { totalNs: 42445686, count: 1 },
            }],
        }
        const host = await render(VaultTab, slice)
        const total = [...host.querySelectorAll('.fk-strip__cell')]
            .find((cell) => cell.querySelector('.fk-strip__label')?.textContent === 'Total')
            ?.querySelector('.fk-strip__value')?.textContent

        // query 1204119 + deserializer 46969 ns; the stored 43696774 still holds the explain and would read 43.70 ms
        expect(host.querySelectorAll('.fk-query')[0].textContent).toContain('Query #1 took 1.25 ms')
        expect(total).toBe('1.25 ms')
    })

    it('an ordinary query shows its values, and its plan under Explained (ULTRA-00171)', async () => {
        const slice = sliceOf(recorded.vault(), 'vault')
        const host = await render(VaultTab, slice)
        const index = slice.entries.findIndex(
            (entry: { queryLanguage: string, query: string }) => entry.queryLanguage === 'aql' && entry.query.includes('token'),
        )
        const entry = slice.entries[index]
        const card = host.querySelectorAll('.fk-query')[index]
        const [name, text] = Object.entries(entry.values as Record<string, string>)[0]

        const texts = [...card.querySelectorAll(':scope > pre')].map((pre) => pre.textContent)
        expect(texts).toContain(JSON.stringify({ [name]: JSON.parse(text) }, null, 2))

        const explained = card.querySelector('details')!
        expect(explained.querySelector('summary')?.textContent).toBe('Explained')
        expect(explained.querySelector('pre')?.textContent).toBe(entry.explain)
    })

    it('a query of a repository that withholds its values says so, and shows neither values nor plan', async () => {
        const slice = sliceOf(recorded.vault(), 'vault')
        const host = await render(VaultTab, slice)
        const cards = [...host.querySelectorAll('.fk-query')]
        const withheld = slice.entries
            .map((entry: { valuesWithheld: boolean, query: string | null }, index: number) => [entry, index] as const)
            .filter(([entry]: readonly [{ valuesWithheld: boolean, query: string | null }, number]) => entry.valuesWithheld)

        expect(withheld.length).toBeGreaterThan(0)
        for (const [entry, index] of withheld) {
            const card = cards[index]
            expect(card.textContent).toContain('Values withheld: this repository holds credentials')
            // The query text, if any, and no values block
            expect(card.querySelectorAll(':scope > pre')).toHaveLength(entry.query ? 1 : 0)
            expect(card.querySelector('details')).toBeNull()
        }
    })

    it('an old Mongo entry, under the label json, says why it has no text and that its bind count is unknown', async () => {
        // Derived from the real record: what the collector wrote for Monko 2026-08-24..2026-10-19.
        const slice = sliceOf(recorded.vault(), 'vault')
        const mongo = slice.entries.find((entry: { queryLanguage: string }) => entry.queryLanguage === 'mongo-bound')
        Object.assign(mongo, { queryLanguage: 'json', query: null, varsCount: 0 })

        const host = await render(VaultTab, slice)
        const card = [...host.querySelectorAll('.fk-query')].find((it) => it.textContent?.includes('MongoDB'))!

        expect(card.textContent).toContain('written before 2026-10-19')
        const bindVars = [...card.querySelectorAll('.fk-strip__cell')].find((cell) => cell.textContent?.includes('Bind vars'))!
        expect(bindVars.querySelector('.fk-strip__value')?.textContent).toBe('unknown')
    })

    it('raw AQL of a repository that withholds its values says why it has no text', async () => {
        // What the collector writes for AqlTypedQuery.of in such a repository: its own label, the text withheld.
        const slice = sliceOf(recorded.vault(), 'vault')
        slice.entries = slice.entries.filter((entry: { queryLanguage: string }) => entry.queryLanguage === 'aql').slice(0, 1)
        Object.assign(slice.entries[0], { queryLanguage: 'aql-raw', query: null, valuesWithheld: true, values: null })

        const host = await render(VaultTab, slice)

        expect(host.querySelector('.fk-query')!.textContent).toContain('(aql-raw): this repository withholds its values')
    })
})

describe('kontainer', () => {
    it('a record lists only services with creations and names the graph it was written against', async () => {
        const slice = sliceOf(recorded.slim(), 'kontainer')
        const host = await render(KontainerTab, slice)

        expect(fact(host, 'Graph fingerprint')).toBe(slice.graphFingerprint)
        expect(host.querySelectorAll('.fk-services tbody tr')).toHaveLength(slice.services.length)
        expect(host.textContent).toContain('Injects and definitions are not part of this record')

        // Each row's Created cell starts with the service's count, read from the record's own key
        const counts = Object.fromEntries(
            [...host.querySelectorAll('.fk-services tbody tr')].map((row) => [
                row.children[0]?.textContent?.trim(),
                row.children[2]?.querySelector(':scope > div')?.textContent?.trim(),
            ]),
        )
        expect(counts).toEqual(Object.fromEntries(slice.services.map((service: { cls: string, count: number }) => [service.cls, `${service.count}`])))
        expect(new Set(Object.values(counts)).size, 'the fixture has services created once and more often').toBeGreaterThan(1)
    })

    it('tells process-wide singletons from this request\'s own by TYPE, not by creation time', async () => {
        const slice = sliceOf(recorded.slim(), 'kontainer')
        const host = await render(KontainerTab, slice)

        const singletons = slice.services.filter((service: { type: string }) => service.type === 'Singleton').length
        expect(singletons).toBeGreaterThan(0)
        expect(singletons).toBeLessThan(slice.services.length)

        const marks = [...host.querySelectorAll('.fk-services tbody td:nth-child(2) .fk-muted')].map((it) => it.textContent?.trim())
        expect(marks.filter((it) => it === 'process-wide')).toHaveLength(singletons)
        expect(marks.filter((it) => it === "this request's")).toHaveLength(slice.services.length - singletons)
        expect(fact(host, 'Services')).toBe(
            `${slice.services.length} instantiated: ${slice.services.length - singletons} this request's own, ${singletons} process-wide singletons`,
        )
    })

    it('a kontainer slice written before 2026-10-19 is not read: the raw tree, like any slice the reader does not know', async () => {
        const host = await render(KontainerTab, {
            numOld: 0,
            numTotal: 1,
            info: {
                services: [
                    {
                        cls: { fqn: 'com.example.Clock' },
                        type: 'Prototype',
                        definition: { creates: { fqn: 'com.example.Clock' }, injectionType: 'Prototype', injects: [], codeLocation: { location: 'Clocks.kt:7' } },
                        instances: [{ cls: { fqn: 'com.example.Clock' }, createdAt: { ts: 1700000000000 } }],
                    },
                ],
            },
        })

        expect(rawTreeOnly(host)).toBe(true)
        expect(host.querySelector('.fk-services')).toBeNull()
    })

    it('a kontainer slice of neither shape falls back to the raw tree', async () => {
        const host = await render(KontainerTab, { services: [] })

        expect(rawTreeOnly(host)).toBe(true)
    })
})

describe('app-config', () => {
    it('shows both trees with the secrets caveat, and the signing key arrives redacted', async () => {
        const slice = sliceOf(recorded.slim(), 'app-config')
        const host = await render(AppConfigTab, slice)

        expect(host.textContent).toContain('a secret held in a plain')
        expect(host.querySelectorAll('.fk-json').length).toBeGreaterThanOrEqual(2)
        expect(JSON.stringify(slice.config)).toContain(FK_REDACTED)
    })
})
