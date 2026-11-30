/**
 * What a refusal says, worded like the Kraft GUI (ULTRA-00190, ULTRA-00198).
 *
 * The insights API answers 404 to every call while insights are off; `getRecord` also answers 404 for a missing
 * record (`okOrNotFound(null)`), never a 2xx with no data. So a 404 is explained: on a record it means missing or
 * insights off, on the list and the graphs insights off. Any other refusal is said as it came.
 *
 * The 404 envelopes are written here in the shape `ApiStatusPages` sends for `NotFoundException` (pinned on the
 * server by `InsightsSwitchOffSpec`) and `okOrNotFound(null)` sends without a message; the 401 is the recorded one.
 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import InsightsDetailPage from '../src/funktorsdk/insights/InsightsDetailPage.vue'
import InsightsListPage from '../src/funktorsdk/insights/InsightsListPage.vue'
import KontainerTab from '../src/funktorsdk/insights/KontainerTab.vue'
import { createGraphSource } from '../src/funktorsdk/insights/graphs.ts'
import {
    click,
    clientOver,
    DATABASE_GRAPH_PATH,
    KONTAINER_GRAPH_PATH,
    mount,
    recorded,
    recordingTransport,
    RECORDS_PATH,
    sliceOf,
} from './support.ts'
import type { Answer, Mounted } from './support.ts'

vi.mock('vis-network/standalone', () => ({ Network: class { destroy(): void {} } }))

const RECORD_404 = 'This record does not exist, or insights are not active on this server.'
const INSIGHTS_OFF = 'Insights are not active on this server: it answers 404 to every insights call.'

let mounted: Mounted | null = null

afterEach(() => {
    mounted?.unmount()
    mounted = null
})

/** A 404 envelope; with [path], the message `ApiStatusPages` adds when insights are off. */
function notFound(path?: string): Answer {
    return {
        status: 404,
        body: {
            status: { value: 404, description: 'Not Found' },
            data: null,
            messages: path === undefined ? null : [{ type: 'error', text: `The Resource '${path}' was not found`, ts: null }],
        },
    }
}

const record = recorded.slim().data.ref
const RECORD_PATH = `/_/funktor/insights/records/${record.bucket}/${record.file}`

async function openRecord(answer: Answer): Promise<string | undefined> {
    const { transport } = recordingTransport({ [RECORD_PATH]: answer })
    mounted = await mount(InsightsDetailPage, { client: clientOver(transport), bucket: record.bucket, file: record.file })
    return mounted.host.querySelector('.fk-notice--error')?.textContent?.trim()
}

async function openList(answer: Answer): Promise<string | undefined> {
    const { transport } = recordingTransport({ [RECORDS_PATH]: answer })
    mounted = await mount(InsightsListPage, { client: clientOver(transport) })
    return mounted.host.querySelector('.fk-notice--error')?.textContent?.trim()
}

describe('the detail page', () => {
    it('a missing record (okOrNotFound, no message) says it may not exist', async () => {
        expect(await openRecord(notFound())).toBe(`${RECORD_404} (404 Not Found)`)
    })

    it('insights off (404 with a message) says the same, with the message', async () => {
        expect(await openRecord(notFound(RECORD_PATH))).toBe(
            `${RECORD_404} (404 Not Found -- The Resource '${RECORD_PATH}' was not found)`,
        )
    })

    it('a blank message is dropped, not shown as an empty tail', async () => {
        const answer = notFound()
        ;(answer.body as { messages: unknown }).messages = [{ type: 'info', text: '  ', ts: null }]

        expect(await openRecord(answer)).toBe(`${RECORD_404} (404 Not Found)`)
    })

    it('a 401 is said as it came, with no 404 meaning', async () => {
        expect(await openRecord({ status: 401, body: recorded.refusal() })).toBe(
            "401 Unauthorized -- Access to the resource 'GET /_/funktor/insights/graphs/kontainer' is not authorized.; " +
                'Failed auth rules: Is SuperUser',
        )
    })

    it('a 2xx without a record says the server sent none', async () => {
        expect(await openRecord({ status: 200, body: { ...recorded.slim(), data: null } })).toBe('The server sent no record.')
    })
})

describe('the list page', () => {
    it('a 404 says insights are not active', async () => {
        expect(await openList(notFound(RECORDS_PATH))).toBe(
            `${INSIGHTS_OFF} (404 Not Found -- The Resource '${RECORDS_PATH}' was not found)`,
        )
    })

    it('a 401 is said as it came, with no 404 meaning', async () => {
        expect(await openList({ status: 401, body: recorded.refusal() })).toMatch(/^401 Unauthorized -- Access /)
    })

    it('a 2xx without a page says the server sent none', async () => {
        expect(await openList({ status: 200, body: { ...recorded.serverInfo(), data: null } })).toBe('The server sent no records.')
    })
})

describe('the graphs', () => {
    function source(answers: Record<string, Answer>) {
        const { transport } = recordingTransport(answers)
        const client = clientOver(transport)
        return createGraphSource(() => client)
    }

    it('a 404 on the kontainer graph says insights are not active', async () => {
        const result = await source({ [KONTAINER_GRAPH_PATH]: notFound(KONTAINER_GRAPH_PATH) }).kontainer(null)

        expect(result).toEqual({
            ok: false,
            reason: `${INSIGHTS_OFF} (404 Not Found -- The Resource '${KONTAINER_GRAPH_PATH}' was not found)`,
        })
    })

    it('a 404 on the database graph says insights are not active', async () => {
        const result = await source({ [DATABASE_GRAPH_PATH]: notFound(DATABASE_GRAPH_PATH) }).database()

        expect(result).toEqual({
            ok: false,
            reason: `${INSIGHTS_OFF} (404 Not Found -- The Resource '${DATABASE_GRAPH_PATH}' was not found)`,
        })
    })

    it('a 2xx without a graph says the server sent none, for either graph', async () => {
        const graphs = source({
            [KONTAINER_GRAPH_PATH]: { status: 200, body: { ...recorded.kontainerGraph(), data: null } },
            [DATABASE_GRAPH_PATH]: { status: 200, body: { ...recorded.databaseGraph(), data: null } },
        })

        expect(await graphs.kontainer(null)).toEqual({ ok: false, reason: 'The server sent no graph.' })
        expect(await graphs.database()).toEqual({ ok: false, reason: 'The server sent no graph.' })
    })

    it('a 401 on a graph is said as it came, with no 404 meaning', async () => {
        const result = await source({ [KONTAINER_GRAPH_PATH]: { status: 401, body: recorded.refusal() } }).kontainer(null)

        expect(result.ok).toBe(false)
        expect(result.ok ? null : result.reason).toMatch(/^401 Unauthorized -- Access /)
    })

    it('the kontainer tab shows that meaning in its notice', async () => {
        const { transport } = recordingTransport({ [KONTAINER_GRAPH_PATH]: notFound(KONTAINER_GRAPH_PATH) })
        const client = clientOver(transport)
        mounted = await mount(KontainerTab, { data: sliceOf(recorded.slim(), 'kontainer') }, createGraphSource(() => client))

        await click(mounted.host, 'Show instances Graph')

        expect(mounted.host.querySelector('.fk-notice--error')?.textContent).toContain(
            `The kontainer graph is not available: ${INSIGHTS_OFF} (404 Not Found`,
        )
    })
})
