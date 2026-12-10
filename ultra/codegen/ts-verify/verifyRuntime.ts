/**
 * Behavioural checks for the HAND-WRITTEN runtime (`runtime/http.ts`, `apiResponse.ts`, `sse.ts`).
 *
 * The generated code is verified against real Slumber output by `verify.ts`. The runtime cannot be
 * checked that way — it is not derived from anything — so it is checked the ordinary way instead:
 * against the behaviour its Kotlin counterparts are documented to have. `tsc --noEmit` covers these
 * files too, because the fixture generator copies them into `generated/`.
 *
 * The imports are STATIC on purpose. A dynamic import would leave the call sites unchecked, and half
 * the value here is proving the runtime's declared types are usable from generated code.
 */
import { apiResponse, isSuccess } from './generated/runtime/apiResponse.ts'
import { ApiError, ApiProtocolError, request, sdkConfig, unwrap } from './generated/runtime/client.ts'
import { buildUrl, fetchTransport } from './generated/runtime/http.ts'
import type { HttpRequest, HttpTransport } from './generated/runtime/http.ts'
import { SseParser, sseStream, stream } from './generated/runtime/sse.ts'
import { ApiAcl } from './generated/runtime/acl.ts'
import { route } from './generated/runtime/route.ts'
import { AuthSession, authTransport, inMemorySession, localStorageSession, sessionRefusal } from './generated/runtime/auth.ts'
import type { SignedIn } from './generated/runtime/auth.ts'
import { applySignIn, completeSignIn } from './generated/runtime/login.ts'
import { startAutoRefresh } from './generated/runtime/refresh.ts'
import { AclLoader } from './generated/runtime/acl-loader.ts'
import type { AclState } from './generated/runtime/acl-loader.ts'
import type { SignInResult } from './generated/runtime/login.ts'
// THROUGH THE BARREL on purpose — this is what makes `tsc` compile index.ts, and `export *`
// is only safe if no two emitted modules export the same name. A collision is a compile error
// here rather than a silent hole in a consumer's build.
import { FxDemoClient } from './generated/index.ts'
import { mountAll, navItems, routes } from './generated/mount.ts'
import type { SdkRoute } from './generated/mount.ts'
import { FxSpeaker } from './generated/talk.ts'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

type Report = (ok: boolean, label: string, detail?: string) => void

/** Runs [fn], returning whether it threw. */
function rejected(fn: () => unknown): boolean {
    try {
        fn()
        return false
    } catch {
        return true
    }
}

function equal(actual: unknown, expected: unknown): boolean {
    return JSON.stringify(actual) === JSON.stringify(expected)
}

/**
 * Awaits [fn] and returns the thrown error's `name`, or `null` when it resolved.
 *
 * Returns the NAME rather than a boolean so a check cannot pass on the wrong error — an assertion
 * that something merely threw is satisfied by a typo in the test itself.
 */
async function rejectedAsync(fn: () => Promise<unknown>): Promise<string | null> {
    try {
        await fn()
        return null
    } catch (e) {
        return (e as Error).name
    }
}

function checkApiResponse(report: Report, generatedDir: string): void {
    const schema = apiResponse(FxSpeaker)

    const sample: unknown = JSON.parse(readFileSync(join(generatedDir, 'apiResponse.sample.json'), 'utf8'))

    try {
        const parsed = schema.parse(sample)

        report(equal(parsed.data, { name: 'Ada', bio: null }), 'apiResponse: unwraps the real payload')
        report(parsed.status.value === 200, 'apiResponse: reads the status object')
        report(parsed.messages?.length === 1, 'apiResponse: reads the messages')
        report(isSuccess(parsed), 'apiResponse: isSuccess is true for 200')
    } catch (e) {
        report(false, 'apiResponse: parses a real envelope', (e as Error).message.split('\n')[0])
    }

    // The payload must be validated, not waved through — an envelope schema that ignored its argument
    // would pass every test above.
    report(
        rejected(() => schema.parse({ status: { value: 200, description: 'OK' }, data: { name: 42 } })),
        'apiResponse: rejects a payload that does not match the data schema',
    )

    report(
        rejected(() => schema.parse({ data: null })),
        'apiResponse: rejects an envelope without a status',
    )

    // `messages` and `insights` carry Kotlin defaults, so a server may omit them entirely.
    report(
        !rejected(() => schema.parse({ status: { value: 204, description: 'No Content' }, data: null })),
        'apiResponse: accepts an envelope without messages or insights',
    )

    // ULTRA-00053: an error answer names its log entry.
    report(
        schema.parse({ status: { value: 500, description: 'Internal Server Error' }, data: null, errorId: '0a1b2c3d4e5f' })
            .errorId === '0a1b2c3d4e5f',
        'apiResponse: keeps the errorId of an error answer',
    )

    report(
        !isSuccess({ status: { value: 404, description: 'Not Found' }, data: null }),
        'apiResponse: isSuccess is false for 404',
    )
}

function checkBuildUrl(report: Report): void {
    report(
        buildUrl('http://x/', '/api/talks/{id}', { id: 'a b' }) === 'http://x/api/talks/a%20b',
        'buildUrl: fills and encodes path params, and joins without a double slash',
    )

    report(
        buildUrl('http://x', '/api/talks', {}, { search: 'a&b', page: 2 }) ===
            'http://x/api/talks?search=a%26b&page=2',
        'buildUrl: appends and encodes query params',
    )

    // Mirrors TypedRouteRenderer, which drops null and empty values rather than sending them empty.
    report(
        buildUrl('http://x', '/api/talks', {}, { search: '', page: null, epp: undefined, ok: false }) ===
            'http://x/api/talks?ok=false',
        'buildUrl: omits null, undefined and empty query params but keeps false',
    )

    report(
        rejected(() => buildUrl('http://x', '/api/talks/{id}')),
        'buildUrl: throws on an unfilled path placeholder',
    )
}

async function checkTransport(report: Report): Promise<void> {
    let seen: RequestInit | undefined

    const fake: typeof fetch = (_url, init) => {
        seen = init
        return Promise.resolve(new Response('{"ok":true}', { status: 404, statusText: 'Not Found' }))
    }

    const request: HttpRequest = {
        method: 'POST',
        url: 'http://x/api',
        headers: { 'Content-Type': 'application/json' },
        body: '{}',
    }

    const response = await fetchTransport(fake).send(request)

    // The whole reason fetch is the default: a 404 comes back as data, exactly as the Kotlin client
    // surfaces non-2xx as a decoded envelope rather than throwing.
    report(response.status === 404, 'fetchTransport: returns non-2xx instead of throwing')
    report(response.body === '{"ok":true}', 'fetchTransport: reads the body of a non-2xx response')
    report(seen?.method === 'POST' && seen?.body === '{}', 'fetchTransport: passes method and body through')

    // `credentials` — general HTTP surface. It was added for the cookie transport that was later
    // dropped, and kept because it is the only way to reach `RequestInit.credentials` at all: a
    // caller talking to an API that sets any cookie has nowhere else to put it. The default must
    // stay UNSET so nothing is sent that the caller did not ask for.
    report(
        !('credentials' in (seen ?? {})),
        'fetchTransport: omits credentials entirely when unset, leaving fetch its own default',
        String(seen !== undefined && 'credentials' in seen),
    )

    await fetchTransport(fake).send({ ...request, credentials: 'include' })
    report(seen?.credentials === 'include', "fetchTransport: passes credentials through when set")

    await fetchTransport(fake).send({ ...request, credentials: 'omit' })
    report(seen?.credentials === 'omit', 'fetchTransport: and passes the other values too')
}

/**
 * `request` is what every generated endpoint member reduces to, so a bug here is a bug in every
 * endpoint at once. The transport is a stub: this checks what the client DOES with a response, which
 * is the part the generator depends on.
 */
async function checkRequest(report: Report): Promise<void> {
    /** A transport that records the request and answers [status] with [body]. */
    function stub(status: number, body: string): { transport: HttpTransport; seen: () => HttpRequest } {
        let captured: HttpRequest | undefined

        return {
            transport: {
                send: (req) => {
                    captured = req
                    return Promise.resolve({ status, statusText: '', body })
                },
            },
            seen: () => captured!,
        }
    }

    const envelope = (data: string) => `{"status":{"value":200,"description":"OK"},"data":${data}}`

    // 1. The happy path: URL built from pattern + params, payload validated, envelope returned.
    {
        const { transport, seen } = stub(200, envelope('{"name":"Ada","bio":null}'))

        const result = await request(
            { baseUrl: 'http://x', transport },
            'GET',
            '/api/speakers/{id}',
            FxSpeaker,
            { path: { id: 'a b' }, query: { q: 'x', empty: '' } },
        )

        report(seen().url === 'http://x/api/speakers/a%20b?q=x', 'request: builds the URL from path and query')
        report(seen().method === 'GET', 'request: sends the declared method')
        report(equal(result.data, { name: 'Ada', bio: null }), 'request: returns the validated payload')
        report(seen().body === undefined, 'request: sends no body when none was given')
    }

    // 2. A body is JSON-encoded and declares its content type; a bodiless GET, HEAD or OPTIONS must NOT declare one,
    //    every other bodiless method must (ULTRA-00299). All halves are asserted: checking only the with-body half
    //    is satisfied by sending Content-Type unconditionally.
    {
        const withBody = stub(200, envelope('null'))

        await request(
            { baseUrl: 'http://x', transport: withBody.transport },
            'POST',
            '/api/speakers',
            FxSpeaker.nullable(),
            { body: { name: 'Ada', bio: null } },
        )

        report(withBody.seen().body === '{"name":"Ada","bio":null}', 'request: JSON-encodes the body')
        report(
            withBody.seen().headers['Content-Type'] === 'application/json',
            'request: declares Content-Type when there is a body',
        )

        const bodiless = stub(200, envelope('null'))

        await request(
            { baseUrl: 'http://x', transport: bodiless.transport },
            'GET',
            '/api/speakers',
            FxSpeaker.nullable(),
        )

        report(
            bodiless.seen().headers['Content-Type'] === undefined,
            'request: a bodiless GET sends no Content-Type',
        )

        // ULTRA-00299: every other method declares JSON without a body too, and sends `{}` like the Kotlin client.
        //   funktor-rest answers 415 otherwise.
        for (const method of ['POST', 'PUT', 'PATCH', 'DELETE']) {
            const unsafe = stub(200, envelope('null'))

            await request({ baseUrl: 'http://x', transport: unsafe.transport }, method, '/api/x', FxSpeaker.nullable())

            report(
                unsafe.seen().headers['Content-Type'] === 'application/json',
                `request: a bodiless ${method} declares Content-Type application/json`,
            )
            report(unsafe.seen().body === '{}', `request: a bodiless ${method} sends {}`)
        }

        for (const method of ['HEAD', 'OPTIONS']) {
            const safe = stub(200, envelope('null'))

            await request({ baseUrl: 'http://x', transport: safe.transport }, method, '/api/x', FxSpeaker.nullable())

            report(
                safe.seen().headers['Content-Type'] === undefined && safe.seen().body === undefined,
                `request: a bodiless ${method} sends neither Content-Type nor body`,
            )
        }
    }

    // 3. THE contract: a non-2xx envelope is returned, never thrown. If this ever regresses, every
    //    generated call site that branches on isSuccess silently becomes unreachable.
    {
        const { transport } = stub(404, '{"status":{"value":404,"description":"Not Found"},"data":null}')

        const result = await request({ baseUrl: 'http://x', transport }, 'GET', '/api/x', FxSpeaker.nullable())

        report(result.status.value === 404, 'request: returns a non-2xx envelope instead of throwing')
        report(!isSuccess(result), 'request: the returned non-2xx envelope reports isSuccess false')
    }

    // 4. A body that is not an envelope must be loud. A proxy's HTML 502 is the common case, and the
    //    silent alternative is a client that returns undefined and blames the caller.
    {
        const { transport } = stub(502, '<html>Bad Gateway</html>')

        const failed = await rejectedAsync(() =>
            request({ baseUrl: 'http://x', transport }, 'GET', '/api/x', FxSpeaker),
        )

        report(failed === 'ApiProtocolError', 'request: throws ApiProtocolError when the body is not JSON')
    }

    // 5. Valid JSON that does not match the generated schema means the SDK is stale — the single most
    //    important thing this module exists to catch, and it must not be waved through.
    {
        const { transport } = stub(200, envelope('{"name":42}'))

        const failed = await rejectedAsync(() =>
            request({ baseUrl: 'http://x', transport }, 'GET', '/api/x', FxSpeaker),
        )

        report(failed === 'ApiProtocolError', 'request: throws ApiProtocolError when the payload is stale')
    }

    // 5b. DATA PROTECTION. An error escapes the application — a global handler passes it to Sentry or
    //     console.error, and Sentry serialises an Error's own enumerable properties. The stale-SDK
    //     path fires on an ordinary successful response, so a retained body is real user data leaving
    //     the origin. These checks assert the payload is NOT reachable, by any of the routes a
    //     reporter would take.
    {
        const secret = 'ada.lovelace@example.com'

        const { transport } = stub(200, envelope(`{"name":"Ada","bio":{"email":"${secret}"}}`))

        let caught: ApiProtocolError | undefined

        try {
            await request({ baseUrl: 'http://x', transport }, 'GET', '/api/x', FxSpeaker)
        } catch (e) {
            caught = e as ApiProtocolError
        }

        report(caught?.name === 'ApiProtocolError', 'privacy: a stale payload still throws')

        report(caught?.body === undefined, 'privacy: the raw body is NOT retained by default')

        report(
            caught !== undefined && !caught.message.includes(secret),
            'privacy: the message does not quote the payload',
        )

        // The route a reporter actually takes. JSON.stringify over an Error walks own enumerable
        // properties, which is exactly what Sentry does.
        report(
            caught !== undefined && !JSON.stringify({ ...caught }).includes(secret),
            'privacy: serialising the error for a reporter does not carry the payload',
        )

        // ...while still saying enough to identify the drift.
        report(
            caught?.issues.some((issue) => issue.includes('bio')) === true,
            'privacy: the drifted FIELD is still named, which is what diagnoses a stale SDK',
            caught?.issues.join(' | '),
        )

        report(caught?.bodyLength !== undefined && caught.bodyLength > 0, 'privacy: the body size is kept')
    }

    // 5c. ...and the opt-out works, so a developer can still reproduce locally.
    {
        const secret = 'grace.hopper@example.com'

        const { transport } = stub(200, envelope(`{"name":"Grace","bio":{"email":"${secret}"}}`))

        const failed = await rejectedAsync(() =>
            request({ baseUrl: 'http://x', transport, debug: true }, 'GET', '/api/x', FxSpeaker),
        )

        report(failed === 'ApiProtocolError', 'privacy: debug mode still throws the same error')

        let caught: ApiProtocolError | undefined

        try {
            await request({ baseUrl: 'http://x', transport, debug: true }, 'GET', '/api/x', FxSpeaker)
        } catch (e) {
            caught = e as ApiProtocolError
        }

        report(
            caught?.body?.includes(secret) === true,
            'privacy: debug: true DOES attach the body, so the flag is not decorative',
        )
    }

    // 6. unwrap: throws on non-2xx, and keeps the envelope reachable on the error.
    {
        const notFound = { status: { value: 404, description: 'Not Found' }, data: null }

        let caught: unknown

        try {
            unwrap(notFound)
        } catch (e) {
            caught = e
        }

        report(caught instanceof ApiError, 'unwrap: throws ApiError on a non-2xx envelope')
        report(
            (caught as ApiError)?.response?.status?.value === 404,
            'unwrap: keeps the envelope on the error, so messages survive the throw',
        )

        report(
            unwrap({ status: { value: 200, description: 'OK' }, data: { name: 'Ada', bio: null } })?.name === 'Ada',
            'unwrap: returns the payload on 2xx',
        )

        // Nullable on success too: noContent() sends null (okOrNotFound() turns a null into a 404).
        report(
            unwrap({ status: { value: 204, description: 'No Content' }, data: null }) === null,
            'unwrap: returns null for a 2xx envelope with no data',
        )
    }
}

/**
 * The end-to-end check: a GENERATED client, constructed and called for real.
 *
 * Everything else here tests hand-written runtime. This is the only place emitted client code is
 * executed, and it exercises the whole chain at once — the class shape, its imports resolving, the
 * schema expression the emitter chose, `request`, and the envelope parse. A Kotlin assertion over the
 * emitted string can only compare it to a string written by the same hand that emitted it.
 */
async function checkGeneratedClient(report: Report): Promise<void> {
    let sent: HttpRequest | undefined

    const transport: HttpTransport = {
        send: (req) => {
            sent = req

            // One stub, answering each route with a payload its own schema accepts — otherwise a
            // parse failure reads as a client bug when it is really a fixture bug.
            //
            // Matched most-specific-first and anchored on the full path: `/speakers` and
            // `/speakers/{id}` return DIFFERENT shapes, and a substring test picked the wrong one.
            const speaker = '{"name":"Ada","bio":null}'

            const talk =
                '{"id":"t-1","title":"Hello","status":"ACTIVE","speakers":[],"tags":[],' +
                '"meta":{},"seats":42,"durationMs":1234,"rating":null,"featured":true}'

            const instant = '{"ts":1785406530000,"timezone":"UTC","human":"2026-07-30T10:15:30.000Z"}'

            const path = new URL(req.url).pathname

            const payload =
                path === '/api/fx/speakers' ? `[${speaker}]`
                : path.startsWith('/api/fx/speakers/') ? talk
                : path.startsWith('/api/fx/talks/') ? talk
                : instant

            return Promise.resolve({
                status: 200,
                statusText: 'OK',
                body: `{"status":{"value":200,"description":"OK"},"data":${payload}}`,
            })
        },
    }

    const client = new FxDemoClient({ baseUrl: 'http://x', transport })

    // 1. The aggregate really constructs its groups, and a member call reaches the transport.
    const speakers = await client.talks.listSpeakers()

    report(sent?.url === 'http://x/api/fx/speakers', 'client: the generated member builds its URL')
    report(sent?.method === 'GET', 'client: the generated member sends its declared method')
    report(
        equal(speakers.data, [{ name: 'Ada', bio: null }]),
        'client: the generated schema parses the payload',
    )

    // 2. A claimed type as the payload — imported from its runtime module, not from models.ts. If the
    //    emitter had imported it from models.ts this file would not even load.
    const time = await client.status.serverTime()

    report(time.data?.timezone === 'UTC', 'client: a claimed payload type parses through the client')
    report(sent?.method === 'GET' && sent?.url === 'http://x/api/fx/time', 'client: second group is wired')

    // 3. A parameterised member: the path param fills the placeholder, the query params append, and
    //    an omitted optional one is left out entirely rather than sent empty.
    await client.talks.getTalk({ id: 'a b', page: 2 })

    report(
        sent?.url === 'http://x/api/fx/talks/a%20b?page=2',
        'client: path params fill the pattern and query params append',
        sent?.url,
    )

    await client.talks.getTalk({ id: 't-1' })

    report(
        sent?.url === 'http://x/api/fx/talks/t-1',
        'client: an omitted optional param is not sent at all',
        sent?.url,
    )

    // 3b. A request body: JSON-encoded and sent, alongside a path parameter.
    await client.talks.importNodes({ id: 't-9' }, [{ name: 'root', children: [], parent: null }])

    report(
        sent?.url === 'http://x/api/fx/talks/t-9/nodes' && sent?.method === 'PUT',
        'client: a body route still builds its URL and method',
        sent?.url,
    )

    report(
        sent?.body === '[{"name":"root","children":[],"parent":null}]',
        'client: the body is JSON-encoded and sent',
        sent?.body,
    )

    report(
        sent?.headers['Content-Type'] === 'application/json',
        'client: a body route declares its content type',
    )

    // 3c. A STREAM. Executed, not merely type-checked: the member has no response schema at all, so
    //     the only thing that can confirm it is usable is consuming it.
    {
        const frames =
            'event: tick\ndata: {"n":1}\n\n' +
            'event: tick\ndata: {"n":2}\n\n'

        let requested: string | undefined

        const fakeFetch: typeof fetch = (url) => {
            requested = String(url)

            return Promise.resolve(
                new Response(frames, { status: 200, headers: { 'Content-Type': 'text/event-stream' } }),
            )
        }

        const seen: Array<{ event: string; data: string }> = []

        for await (const event of client.status.watch({ room: 'r 1' }, { fetchImpl: fakeFetch })) {
            seen.push({ event: event.event, data: event.data })
        }

        report(
            requested === 'http://x/api/fx/watch/r%201',
            'client: a stream builds and encodes its URL',
            requested,
        )

        report(
            equal(seen, [
                { event: 'tick', data: '{"n":1}' },
                { event: 'tick', data: '{"n":2}' },
            ]),
            'client: a stream yields the parsed events',
        )

        // The decision this records: events carry RAW data strings, because the payload type is not on
        // the route. If that ever changes, this line stops compiling and the choice gets revisited.
        report(
            typeof seen[0]?.data === 'string',
            'client: stream event data is an unparsed string, per the untyped-SSE decision',
        )
    }

    // 3d. CANCELLATION. `client.ts` documents `signal` as the way to cancel on unmount, and until
    //     2026-07-31 no generated member could pass one — the option existed and was unreachable.
    {
        const controller = new AbortController()

        let seenSignal: AbortSignal | undefined

        const transport: HttpTransport = {
            send: (req) => {
                seenSignal = req.signal

                // Per-route payload, or the schema rejects it and the failure reads as a client bug.
                const data = req.url.includes('/talks/')
                    ? '{"id":"t-1","title":"Hello","status":"ACTIVE","speakers":[],"tags":[],' +
                      '"meta":{},"seats":42,"durationMs":1234,"rating":null,"featured":true}'
                    : '[]'

                return Promise.resolve({
                    status: 200,
                    statusText: 'OK',
                    body: `{"status":{"value":200,"description":"OK"},"data":${data}}`,
                })
            },
        }

        const cancellable = new FxDemoClient({ baseUrl: 'http://x', transport })

        await cancellable.talks.listSpeakers({ signal: controller.signal })

        report(
            seenSignal === controller.signal,
            "client: a caller's AbortSignal reaches the transport (no-params member)",
        )

        // A member WITH params takes a different emit branch — the options spread lands inside the
        // built object rather than being the whole object. Both branches must forward the signal.
        seenSignal = undefined

        await cancellable.talks.getTalk({ id: 't-1' }, { signal: controller.signal })

        report(
            seenSignal === controller.signal,
            "client: a caller's AbortSignal reaches the transport (member with params)",
        )

        // ...and the generated path/query still arrive when options are also passed. The spread is
        // last, so this is the check that a caller cannot clobber the route the generator derived.
        let seenUrl: string | undefined

        const recording: HttpTransport = {
            send: (req) => {
                seenUrl = req.url
                return Promise.resolve({
                    status: 200,
                    statusText: 'OK',
                    body:
                        '{"status":{"value":200,"description":"OK"},"data":' +
                        '{"id":"t-1","title":"Hello","status":"ACTIVE","speakers":[],"tags":[],' +
                        '"meta":{},"seats":42,"durationMs":1234,"rating":null,"featured":true}}',
                })
            },
        }

        await new FxDemoClient({ baseUrl: 'http://x', transport: recording })
            .talks.getTalk({ id: 't-1', page: 3 }, { signal: controller.signal })

        report(
            seenUrl === 'http://x/api/fx/talks/t-1?page=3',
            'client: passing options does not displace the generated path and query',
            seenUrl,
        )
    }

    // 4. NEGATIVE TYPE CHECKS. Calling a member correctly proves the signature EXISTS; it does not
    //    prove the signature is ENFORCED — emitting every parameter as optional passes every check
    //    above. `@ts-expect-error` inverts that: tsc fails when the line STOPS erroring, so these
    //    break the moment the emitted types get looser.

    // @ts-expect-error `id` has no Kotlin default, so omitting it must not compile.
    void client.talks.getTalk({ page: 1 })

    // @ts-expect-error `order` is a union of the enum's constants, not an arbitrary string.
    void client.talks.getTalk({ id: 't-1', order: 'SIDEWAYS' })

    // @ts-expect-error a path param is a string; passing an object would stringify to "[object Object]".
    void client.talks.getTalk({ id: { nope: true } })

    // @ts-expect-error an unknown parameter is a typo, not something to send silently.
    void client.talks.getTalk({ id: 't-1', pge: 2 })

    // @ts-expect-error the body is typed, so a wrong shape must not compile.
    void client.talks.importNodes({ id: 't-9' }, [{ nope: true }])

    // @ts-expect-error a body route still requires its params argument.
    void client.talks.importNodes([{ name: 'root', children: [], parent: null }])

    // @ts-expect-error a stream still requires its path params.
    void client.status.watch({})

    report(true, 'client: the emitted signature rejects wrong calls (7 @ts-expect-error sites)')

    // 5. THE reason members are arrow-function class fields. A prototype method type-checks here and
    //    throws at run time, and this is the Vue-composable idiom, so it would break in real use.
    const { listSpeakers } = client.talks

    try {
        const destructured = await listSpeakers()

        report(
            equal(destructured.data, [{ name: 'Ada', bio: null }]),
            'client: a destructured member still works (arrow field, not prototype method)',
        )
    } catch (e) {
        report(false, 'client: a destructured member still works', (e as Error).message.split('\n')[0])
    }
}

/**
 * Route identity and the access lookup.
 *
 * The reason this is not covered by `checkGeneratedClient`: a positive call proves a member is
 * CALLABLE after the wrap, not that its signature survived intact. The negative sites below prove
 * that, and they fail loudly — tsc reports TS2578 when a `@ts-expect-error` stops erroring.
 *
 * Measured while mutation-testing, so nobody re-derives it: widening `route()`'s bound to
 * `(...args: any[]) => any` changes NOTHING here, because `F` is inferred from the argument either
 * way. The bound is a strictness choice, not a correctness one.
 */
async function checkRouteAndAcl(report: Report): Promise<void> {
    // A transport answering only what this group's one real call needs.
    const transport: HttpTransport = {
        send: () => Promise.resolve({
            status: 200,
            statusText: 'OK',
            body: '{"status":{"value":200,"description":"OK"},"data":[{"name":"Ada","bio":null}]}',
        }),
    }

    const client = new FxDemoClient({ baseUrl: 'http://x', transport })

    // 1. A member carries its own identity, and it is the PATTERN, not a filled-in URL — that is
    //    what the access matrix is keyed by.
    report(client.talks.getTalk.method === 'GET', 'route: member carries its method')
    report(
        client.talks.getTalk.uri === '/api/fx/talks/{id}',
        'route: member carries its uri PATTERN, placeholders intact',
        client.talks.getTalk.uri,
    )
    report(client.status.latest.method === 'POST', 'route: a non-GET member carries its own method')
    report(
        client.status.watch.uri === '/api/fx/watch/{room}',
        'route: a STREAM member is wrapped too',
        client.status.watch.uri,
    )

    // 2. The wrap is transparent: the member still calls, and still returns its validated payload.
    try {
        const speakers = await client.talks.listSpeakers()

        report(
            equal(speakers.data, [{ name: 'Ada', bio: null }]),
            'route: a wrapped member still performs its call',
        )
    } catch (e) {
        report(false, 'route: a wrapped member still performs its call', (e as Error).message.split('\n')[0])
    }

    // 3. And it still survives destructuring — `Object.assign` mutates the per-instance arrow field,
    //    so there is no prototype to lose.
    const { getTalk } = client.talks
    report(getTalk.uri === '/api/fx/talks/{id}', 'route: metadata survives destructuring')

    // 4. The ACL, against a matrix using the same keys the generator emits.
    const acl = new ApiAcl({
        entries: [
            { method: 'GET', uri: '/api/fx/talks/{id}', level: 'Granted' },
            { method: 'GET', uri: '/api/fx/speakers', level: 'Partial' },
            { method: 'POST', uri: '/api/fx/status', level: 'Denied' },
        ],
    })

    const grid: Array<[string, boolean, boolean, boolean, boolean]> = [
        // label, canAccess, canFullyAccess, canPartiallyAccess, isDenied
        ['Granted', true, true, false, false],
        ['Partial', true, false, true, false],
        ['Denied', false, false, false, true],
    ]
    const refs = [client.talks.getTalk, client.talks.listSpeakers, client.status.latest]

    grid.forEach(([label, canAccess, canFully, canPartially, denied], i) => {
        const r = refs[i]!
        report(acl.canAccess(r) === canAccess, `acl: ${label} canAccess`)
        report(acl.canFullyAccess(r) === canFully, `acl: ${label} canFullyAccess`)
        report(acl.canPartiallyAccess(r) === canPartially, `acl: ${label} canPartiallyAccess`)
        report(acl.isDenied(r) === denied, `acl: ${label} isDenied`)
    })

    // 5. Absence is how denial is transmitted — the server OMITS denied rows, so a route the matrix
    //    never mentions must read Denied. Dropping the `?? 'Denied'` fallback would grant it.
    report(
        acl.getAccessLevel(client.talks.importNodes) === 'Denied',
        'acl: a route absent from the matrix is Denied, not undefined',
        String(acl.getAccessLevel(client.talks.importNodes)),
    )
    report(ApiAcl.empty.isDenied(client.talks.getTalk), 'acl: the empty ACL denies everything')

    // 6. A near-miss must NOT match. Same uri, different method — and a filled-in URL rather than
    //    the pattern, which is the mistake a caller would make by hand.
    const nearMiss = new ApiAcl({
        entries: [
            { method: 'POST', uri: '/api/fx/talks/{id}', level: 'Granted' },
            { method: 'GET', uri: '/api/fx/talks/t-1', level: 'Granted' },
        ],
    })
    report(nearMiss.isDenied(client.talks.getTalk), 'acl: method is part of the key')

    // 7. The ACL methods are arrow fields too, so composables can destructure them.
    const { canAccess } = acl
    report(canAccess(client.talks.getTalk), 'acl: a destructured predicate still works')

    // 8. PUBLICNESS. The reason it exists: the matrix endpoint is itself authenticated, so a
    //    logged-out visitor has none — and without this the ACL denies `signIn` and the user can
    //    never reach a state where a matrix could be fetched.
    report(client.status.signIn.isPublic, 'route: a public endpoint is marked isPublic')
    report(!client.talks.getTalk.isPublic, 'route: a normal endpoint is not')

    const anon = ApiAcl.empty

    report(
        anon.canAccess(client.status.signIn),
        'acl: an ANONYMOUS visitor with no matrix can still reach a public route',
    )
    report(
        !anon.canAccess(client.talks.getTalk),
        'acl: and is still denied everything else',
    )
    report(
        !anon.canFullyAccess(client.status.signIn),
        'acl: canFullyAccess does NOT short-circuit — the strict predicate must not be the loose one',
    )
    report(
        anon.getAccessLevel(client.status.signIn) === 'Denied',
        'acl: getAccessLevel still reports the raw matrix answer, unaffected by isPublic',
    )

    // A public route the matrix DOES mention keeps the matrix's answer for the strict predicate.
    const withMatrix = new ApiAcl({
        entries: [{ method: 'POST', uri: '/api/fx/signin', level: 'Granted' }],
    })
    report(
        withMatrix.canFullyAccess(client.status.signIn),
        'acl: a public route present in the matrix is fully accessible',
    )

    // 9. Route metadata is frozen, so `readonly` is STRUCTURAL, not merely type-level. Without the
    //    freeze the assignment below type-errors and then silently succeeds at run time, repointing
    //    a member's identity — and the access lookup keys off exactly that.
    let threw = false
    try {
        // @ts-expect-error readonly at the type level; frozen at run time. Both must hold.
        client.talks.getTalk.uri = '/api/fx/somewhere-else'
    } catch {
        threw = true
    }

    report(threw, 'route: metadata is frozen, so nothing can repoint a member at run time')
    report(
        client.talks.getTalk.uri === '/api/fx/talks/{id}',
        'route: the uri survived the attempt to rewrite it',
        client.talks.getTalk.uri,
    )

    // 10. NEGATIVE TYPE CHECKS. Only sites that are NOT already covered by `checkGeneratedClient` —
    //    that block runs against the same wrapped client, so repeating its parameter checks here
    //    would prove nothing and cannot fail independently.

    // @ts-expect-error HttpMethod is a closed union, so a typo cannot survive.
    void route('TRACE', '/x', () => undefined)

    // @ts-expect-error a bare function is not a RouteRef.
    void acl.canAccess(() => undefined)

    // @ts-expect-error the matrix level is a closed union.
    void new ApiAcl({ entries: [{ method: 'GET', uri: '/x', level: 'Maybe' }] })

    // The PAYLOAD type through the wrap. The positive check above compares values at run time, which
    // passes just as well if `data` degraded to `any` — only this fails if it did.
    const typed = await client.talks.listSpeakers()
    // @ts-expect-error the awaited payload keeps its element type; `nope` is not on FxSpeaker.
    void typed.data?.[0]?.nope

    report(true, 'route/acl: the emitted types reject wrong use (4 @ts-expect-error sites)')
}

/** A bearer sign-in payload, shaped exactly like the generated `AuthSignInResponseSuccess`. */
function bearer(token: string, expiresAtMs?: number): SignedIn<{ roles?: string[] }> {
    return {
        session: { _type: 'bearer', token },
        permissions: { roles: ['ops'] },
        expiresAt: expiresAtMs === undefined ? null : { ts: expiresAtMs },
        userId: 'u-1',
    }
}

/**
 * The auth session runtime.
 *
 * Executed, not merely type-checked: every interesting property is runtime behaviour — whether a
 * listener sees the first frame, whether the header is on the wire, whether a reload restores.
 */
async function checkAuthSession(report: Report): Promise<void> {
    const store = inMemorySession()
    const session = new AuthSession<{ roles?: string[] }>(store)

    report(!session.state().isLoggedIn, 'auth: a fresh session is logged out')

    const seen: boolean[] = []
    const stop = session.subscribe((s) => seen.push(s.isLoggedIn))

    report(equal(seen, [false]), 'auth: subscribe fires at once with the current state')

    session.signedIn(bearer('tok-1', 1_800_000_000_000))

    report(session.state().isLoggedIn, 'auth: signedIn logs in')
    report(session.state().token === 'tok-1', 'auth: a bearer session exposes its token')
    report(equal(session.state().permissions, { roles: ['ops'] }), 'auth: permissions come from the RESPONSE')
    report(session.state().expiresAt === 1_800_000_000_000, 'auth: expiresAt is read from `.ts`')
    report(session.state().userId === 'u-1', 'auth: and the user id')
    report(equal(seen, [false, true]), 'auth: subscribers are notified')

    // THE reason the whole payload is persisted rather than just a token: nothing decodes a JWT any
    // more, so after a reload the expiry and permissions would otherwise be gone, the session would
    // never schedule a refresh, and it would present as "randomly logged out".
    const reloaded = new AuthSession<{ roles?: string[] }>(store)

    report(reloaded.state().isLoggedIn, 'auth: a new session restores from storage')
    report(reloaded.state().expiresAt === 1_800_000_000_000, 'auth: and its EXPIRY survives the reload')
    report(equal(reloaded.state().permissions, { roles: ['ops'] }), 'auth: and its permissions')

    report(session.isExpiring(0, 1_700_000_000_000) === false, 'auth: not expiring long before exp')
    report(session.isExpiring(0, 1_900_000_000_000) === true, 'auth: expiring after exp')
    report(
        new AuthSession(inMemorySession()).isExpiring(60_000) === false,
        'auth: a logged-out session is never "expiring"',
    )

    const noExp = new AuthSession<{ roles?: string[] }>(inMemorySession())
    noExp.signedIn(bearer('tok-2'))
    report(
        noExp.isExpiring(Number.MAX_SAFE_INTEGER) === false,
        'auth: a session with no expiry is never "expiring" — `exp` is optional in RFC 7519',
    )

    stop()
    session.signedIn(bearer('tok-3'))
    report(equal(seen, [false, true]), 'auth: unsubscribe stops notifications')

    session.signOut()
    report(!session.state().isLoggedIn, 'auth: signOut logs out')
    report(store.read() === null, 'auth: signOut clears storage')

    const junkPayloads = [
        '',
        'not json',
        '{}',
        '{"session":null}',
        '{"session":{"_type":"nope"}}',
        // A carrier that DECLARES bearer but carries no token. The dangerous one: without the
        // `typeof token === 'string'` guard this restores to `isLoggedIn: true` with nothing to
        // send, so the UI shows a signed-in user while every request goes out anonymous.
        '{"session":{"_type":"bearer"}}',
        '{"session":{"_type":"bearer","token":null}}',
        '{"session":{"_type":"bearer","token":42}}',
        // Cookie mode is gone. A payload naming it must not rehydrate — this client can no longer
        // speak that transport, whatever the blob claims.
        //
        // The token is there ON PURPOSE. Found by mutation: without it, widening the check back to
        // `kind !== 'bearer' && kind !== 'cookie'` left every case green, because the tokenless blob
        // was being rejected by the token guard below and the discriminator check was never the
        // thing under test. This is the one input only the discriminator can refuse — and it is also
        // the shape an attacker would hand-write, since no SDK ever emitted it.
        '{"session":{"_type":"cookie","token":"stolen"}}',
    ]

    for (const junk of junkPayloads) {
        const bad = inMemorySession()
        bad.write(junk)
        try {
            report(!new AuthSession(bad).state().isLoggedIn, `auth: corrupt storage '${junk}' restores logged-out`)
        } catch (e) {
            report(false, `auth: corrupt storage '${junk}' restores logged-out`, (e as Error).message)
        }
    }

    // An ALREADY-EXPIRED stored session restores as logged OUT. A dead token cannot be refreshed —
    // the refresh endpoint needs a live one — so restoring it left a shell that rendered the stored
    // permissions while every call 401'd, and startAutoRefresh retried every 30s for as long as the
    // tab stayed open. Fixed timestamps, so this does not depend on when the suite runs.
    {
        const past = inMemorySession()
        past.write(JSON.stringify(bearer('dead', 1_000_000_000_000))) // 2001
        report(!new AuthSession(past).state().isLoggedIn, 'auth: an EXPIRED stored session restores logged-out')

        const future = inMemorySession()
        future.write(JSON.stringify(bearer('live', 4_000_000_000_000))) // 2096
        report(new AuthSession(future).state().isLoggedIn, 'auth: an unexpired one still restores')

        // `null` expiry means the session states NO expiry, which is not the same as expired.
        const noExp = inMemorySession()
        noExp.write(JSON.stringify(bearer('forever')))
        report(new AuthSession(noExp).state().isLoggedIn, 'auth: and "no expiry" is not treated as expired')
    }

    // `signedIn` must refuse what `restore` refuses. It used to accept a tokenless carrier straight
    // off the wire, so the same malformed payload was rejected coming OUT of storage and accepted
    // going IN — a session that worked until the first reload.
    {
        const store = inMemorySession()
        const s = new AuthSession<{ roles?: string[] }>(store)
        s.signedIn({ session: { _type: 'bearer' }, permissions: { roles: ['ops'] } } as never)

        report(!s.state().isLoggedIn, 'auth: signedIn REFUSES a carrier with no token')
        report(store.read() === null, 'auth: and does not persist it')
    }

    // The generation counter — what lets an async caller tell "still the same session" from
    // "someone is logged in", which `isLoggedIn` cannot express.
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        const g0 = s.generation()
        s.signedIn(bearer('t1'))
        const g1 = s.generation()
        s.signOut()
        const g2 = s.generation()
        s.signedIn(bearer('t2'))

        report(g1 !== g0 && g2 !== g1 && s.generation() !== g2, 'auth: generation changes on every sign-in and sign-out')
    }

    let sent: HttpRequest | undefined
    const inner: HttpTransport = {
        send: (req) => {
            sent = req
            return Promise.resolve({ status: 200, statusText: 'OK', body: '{}' })
        },
    }

    const live = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const wrapped = authTransport(inner, live)

    await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })
    report(sent?.headers['Authorization'] === undefined, 'auth: logged out means no header')
    report(sent?.credentials === undefined, 'auth: and no credentials')

    live.signedIn(bearer('tok-123'))
    await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })
    report(sent?.headers['Authorization'] === 'Bearer tok-123', 'auth: bearer attaches the header')
    report(sent?.credentials === undefined, 'auth: bearer does NOT set credentials')

    live.signOut()
    await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })
    report(sent?.headers['Authorization'] === undefined, 'auth: signOut takes effect immediately')

    live.signedIn(bearer('tok-9'))
    await wrapped.send({
        method: 'GET',
        url: 'http://x/a',
        headers: { Authorization: 'Bearer explicit' },
    })
    report(
        sent?.headers['Authorization'] === 'Bearer explicit',
        'auth: an explicit Authorization header is never overwritten',
    )

    // ...and the same holds for a LOWERCASE one. HTTP header names are case-insensitive, and `fetch`
    // merges a differently-cased duplicate into one comma-joined value rather than letting the
    // caller's win — so the override silently became `Bearer explicit, Bearer tok-9`, which is not a
    // credential any server can parse.
    await wrapped.send({
        method: 'GET',
        url: 'http://x/a',
        headers: { authorization: 'Bearer lowercase' },
    })
    report(
        Object.keys(sent?.headers ?? {}).length === 1,
        'auth: a lowercase authorization header is respected, not duplicated',
        JSON.stringify(sent?.headers),
    )

    const viaLocal = localStorageSession('funktor.test.session')
    viaLocal.write('persisted')
    report(viaLocal.read() === 'persisted', 'auth: localStorage strategy round-trips (or falls back)')
    viaLocal.clear()
    report(viaLocal.read() === null, 'auth: and clears')
}

/**
 * The answer to a refused session (ULTRA-00136): `session_stale` refreshes once and resends, `session_ended` ends
 * the local session (or calls the app's callback). Driven against a fake server that knows which tokens are live.
 */
async function checkSessionRefusal(report: Report): Promise<void> {
    const refused = (code: string) => ({
        status: 401,
        statusText: 'Unauthorized',
        body: JSON.stringify({
            status: { value: 401, description: 'Unauthorized' },
            data: null,
            messages: [{ type: 'error', text: code }, { type: 'error', text: 'Access ... is not authorized.' }],
        }),
    })
    const ok = (body: string) => ({ status: 200, statusText: 'OK', body })
    const success = (token: string) => envelope(200, { _type: 'success' as const, ...bearer(token) })

    report(sessionRefusal(refused('session_stale')) === 'session_stale', 'session: a stale 401 is recognised')
    report(sessionRefusal(refused('session_ended')) === 'session_ended', 'session: an ended 401 is recognised')
    report(sessionRefusal(refused('nope')) === null, 'session: any other 401 is not a session refusal')
    report(sessionRefusal({ ...refused('session_ended'), status: 403 }) === null, 'session: only on a 401')
    report(sessionRefusal({ status: 401, statusText: 'x', body: '<html>' }) === null, 'session: a non-JSON body is none')

    /** A server where [live] tokens get 200 and [stale] ones a stale 401; anything else an ended 401. */
    function server(live: Set<string>, stale: Set<string>) {
        const seen: string[] = []
        const transport: HttpTransport = {
            send: (req) => {
                const token = (req.headers['Authorization'] ?? '').replace('Bearer ', '')
                seen.push(token)
                if (live.has(token)) return Promise.resolve(ok(`"hello ${token}"`))
                if (stale.has(token)) return Promise.resolve(refused('session_stale'))
                return Promise.resolve(refused('session_ended'))
            },
        }
        return { transport, seen }
    }

    // Stale: one refresh, the request goes out again with the new token, and its answer is what the caller gets
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport, seen } = server(new Set(['new']), new Set(['old']))
        let refreshes = 0
        const wrapped = authTransport(transport, s, {
            refresh: () => { refreshes += 1; return Promise.resolve(success('new')) },
        })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 200 && res.body === '"hello new"', 'session: stale refreshes and resends', res.body)
        report(refreshes === 1, 'session: exactly one refresh')
        report(equal(seen, ['old', 'new']), 'session: the resend carries the NEW token', JSON.stringify(seen))
        report(s.state().token === 'new', 'session: the refreshed session is stored')
    }

    // Concurrent stale answers share one refresh
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport } = server(new Set(['new']), new Set(['old']))
        let refreshes = 0
        const wrapped = authTransport(transport, s, {
            refresh: () => {
                refreshes += 1
                return new Promise((resolve) => setTimeout(() => resolve(success('new')), 5))
            },
        })

        const all = await Promise.all([1, 2, 3].map(() => wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })))

        report(all.every((r) => r.status === 200), 'session: concurrent stale requests all succeed')
        report(refreshes === 1, 'session: and share ONE refresh', String(refreshes))
    }

    // Still stale after the refresh: no loop, the second answer is handed back
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport, seen } = server(new Set(), new Set(['old', 'new']))
        let refreshes = 0
        const wrapped = authTransport(transport, s, {
            refresh: () => { refreshes += 1; return Promise.resolve(success('new')) },
        })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && refreshes === 1 && seen.length === 2, 'session: refresh and resend happen ONCE')
    }

    // Ended: the local session ends by default
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('gone'))
        const { transport } = server(new Set(), new Set())
        const wrapped = authTransport(transport, s, { refresh: () => Promise.resolve(success('x')) })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401, 'session: an ended session answers its 401')
        report(!s.state().isLoggedIn, 'session: and is signed out locally by default')
    }

    // Ended with a callback: the app decides, nothing is signed out by the runtime
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('gone'))
        const { transport } = server(new Set(), new Set())
        let called = 0
        const wrapped = authTransport(transport, s, { onSessionEnded: () => { called += 1 } })

        await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(called === 1, 'session: onSessionEnded is called once')
        report(s.state().isLoggedIn, 'session: and the runtime leaves the session to it')
    }

    // A refresh that is refused (the org access is gone): the session cannot recover, so it ends
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport } = server(new Set(), new Set(['old']))
        const wrapped = authTransport(transport, s, {
            refresh: () => Promise.resolve(envelope(403, null, 'No organisation access')) as never,
        })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && !s.state().isLoggedIn, 'session: a refused refresh ends the session')
    }

    // A refresh that fails in transit is not a session decision: the stale answer is returned, the session kept
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport } = server(new Set(), new Set(['old']))
        const wrapped = authTransport(transport, s, { refresh: () => Promise.reject(new Error('offline')) })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && s.state().token === 'old', 'session: an offline refresh keeps the session')
    }

    // A refresh that lands after a sign-out does not bring the session back
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport } = server(new Set(['new']), new Set(['old']))
        const wrapped = authTransport(transport, s, {
            refresh: () => { s.signOut(); return Promise.resolve(success('new')) },
        })

        await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(!s.state().isLoggedIn, 'session: a refresh superseded by a sign-out is dropped')
    }

    // Without a refresh function a stale answer is handed back as it is (the app opted out)
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport, seen } = server(new Set(), new Set(['old']))
        const wrapped = authTransport(transport, s)

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && seen.length === 1 && s.state().isLoggedIn, 'session: no refresh, no retry')
    }

    // The refresh request itself answered stale (it goes through this transport): no deadlock, no second refresh
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport } = server(new Set(), new Set(['old']))
        let refreshes = 0
        const wrapped: HttpTransport = authTransport(transport, s, {
            refresh: async () => {
                refreshes += 1
                const res = await wrapped.send({ method: 'GET', url: 'http://x/refresh', headers: {} })
                return JSON.parse(res.body)
            },
        })

        const outcome = await Promise.race([
            wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} }).then((r) => r.status),
            new Promise((resolve) => setTimeout(() => resolve('deadlock'), 500)),
        ])

        report(outcome === 401, 'session: a stale answer to the refresh itself does not deadlock', String(outcome))
        report(refreshes === 1, 'session: and starts no second refresh', String(refreshes))
    }

    // An ended answer for a token that is no longer the session's (signed in again meanwhile) ends nothing
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('gone'))
        let ended = 0
        const slow: HttpTransport = {
            send: async () => {
                s.signedIn(bearer('fresh'))
                return refused('session_ended')
            },
        }
        const wrapped = authTransport(slow, s, { onSessionEnded: () => { ended += 1 } })

        await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(ended === 0 && s.state().token === 'fresh', 'session: a late ended answer leaves the new session alone')
    }

    // A late stale answer (the session was refreshed meanwhile) is resent with the current token, no second refresh
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const seen: string[] = []
        const late: HttpTransport = {
            send: async (req) => {
                const token = (req.headers['Authorization'] ?? '').replace('Bearer ', '')
                seen.push(token)
                if (token === 'old') {
                    s.signedIn(bearer('new'))
                    return refused('session_stale')
                }
                return ok(`"hello ${token}"`)
            },
        }
        let refreshes = 0
        const wrapped = authTransport(late, s, {
            refresh: () => { refreshes += 1; return Promise.resolve(success('newer')) },
        })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 200 && refreshes === 0, 'session: a late stale answer is resent without refreshing')
        report(equal(seen, ['old', 'new']), 'session: with the current token', JSON.stringify(seen))
    }

    // A late stale answer to ANOTHER user's request is not resent with this user's token
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('alice'))
        const seen: string[] = []
        const late: HttpTransport = {
            send: async (req) => {
                const token = (req.headers['Authorization'] ?? '').replace('Bearer ', '')
                seen.push(token)
                if (token === 'alice') {
                    s.signedIn({ ...bearer('bob'), userId: 'u-2' })
                    return refused('session_stale')
                }
                return ok(`"hello ${token}"`)
            },
        }
        const wrapped = authTransport(late, s, { refresh: () => Promise.resolve(success('x')) })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && equal(seen, ['alice']), 'session: another user\'s request is never resent', JSON.stringify(seen))
    }

    // Two sessions without a user id are not the same user: no resend across them
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ ...bearer('one'), userId: null })
        const seen: string[] = []
        const late: HttpTransport = {
            send: async (req) => {
                const token = (req.headers['Authorization'] ?? '').replace('Bearer ', '')
                seen.push(token)
                if (token === 'one') {
                    s.signedIn({ ...bearer('two'), userId: null })
                    return refused('session_stale')
                }
                return ok(`"hello ${token}"`)
            },
        }
        const wrapped = authTransport(late, s, { refresh: () => Promise.resolve(success('x')) })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && equal(seen, ['one']), 'session: two sessions without a user id are not one user', JSON.stringify(seen))
    }

    // A refresh that lost to another one (the session moved on while it ran): resend with the token that won
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport, seen } = server(new Set(['winner']), new Set(['old']))
        const wrapped = authTransport(transport, s, {
            refresh: () => {
                s.signedIn(bearer('winner'))
                return Promise.resolve(success('loser'))
            },
        })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 200 && equal(seen, ['old', 'winner']), 'session: a lost refresh resends with the winner', JSON.stringify(seen))
    }

    // Two requests ended at once: the callback runs once
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('gone'))
        const { transport } = server(new Set(), new Set())
        let ended = 0
        const wrapped = authTransport(transport, s, { onSessionEnded: () => { ended += 1 } })

        await Promise.all([1, 2].map(() => wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })))

        report(ended === 1, 'session: onSessionEnded runs once per session', String(ended))
    }

    // A refresh the server could not answer (5xx) is not a session decision
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('old'))
        const { transport } = server(new Set(), new Set(['old']))
        const wrapped = authTransport(transport, s, {
            refresh: () => Promise.resolve(envelope(502, null, 'Bad Gateway')) as never,
        })

        const res = await wrapped.send({ method: 'GET', url: 'http://x/a', headers: {} })

        report(res.status === 401 && s.state().token === 'old', 'session: a 5xx refresh keeps the session')
    }

    // An explicit Authorization header is the caller's business: no refresh, no sign-out
    {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn(bearer('mine'))
        const { transport } = server(new Set(), new Set())
        let refreshes = 0
        const wrapped = authTransport(transport, s, {
            refresh: () => { refreshes += 1; return Promise.resolve(success('x')) },
        })

        await wrapped.send({ method: 'GET', url: 'http://x/a', headers: { Authorization: 'Bearer other' } })

        report(refreshes === 0 && s.state().isLoggedIn, 'session: a foreign token is left alone')
    }
}

/** An envelope carrying [data] at [status]. */
function envelope<T>(status: number, data: T | null, message?: string) {
    return {
        status: { value: status, description: 'x' },
        data,
        messages: message === undefined ? null : [{ type: 'error' as const, text: message, ts: null }],
    }
}

/**
 * The sign-in flow.
 *
 * The point of the module: `AuthSignInResponse` has two branches and `org-selection-required` IS NOT A
 * FAILURE. Treating it as a bad password is the obvious bug and it is silent.
 */
async function checkLoginFlow(report: Report): Promise<void> {
    const success: SignInResult<{ roles?: string[] }> = {
        _type: 'success',
        session: { _type: 'bearer', token: 'tok-1' },
        permissions: { roles: ['ops'] },
        expiresAt: { ts: 1_800_000_000_000 },
        userId: 'u-1',
    }

    // 1. Success stores the session and reports it.
    const s1 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const ok = applySignIn(s1, envelope(200, success))

    report(ok._type === 'signed-in', 'login: success is signed-in')
    report(s1.state().isLoggedIn, 'login: and the session is stored')
    report(
        ok._type === 'signed-in' && ok.session.token === 'tok-1',
        'login: the outcome carries the resulting session state',
    )

    // 2. The NON-FAILURE branch must NOT create a session — its token grants one next step.
    const s2 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const org = applySignIn(s2, envelope(200, {
        _type: 'org-selection-required' as const,
        selectionToken: 'sel-1',
        organisations: [{ id: 'o-1', name: 'Acme' }],
    }))

    report(org._type === 'org-selection-required', 'login: org selection is NOT a failure')
    report(
        org._type === 'org-selection-required' && org.selectionToken === 'sel-1',
        'login: and carries its single-use token',
    )
    report(!s2.state().isLoggedIn, 'login: org selection does NOT log the user in')

    // An older server's `activation-required` (gone since email first) is a variant this SDK no longer knows.
    const s3 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const act = applySignIn(s3, envelope(200, { _type: 'activation-required', resendToken: 'r-1' } as never))

    report(act._type === 'rejected', 'login: an old server\'s activation-required is rejected')
    report(!s3.state().isLoggedIn, 'login: and does NOT log the user in')

    // 3. Rejection is ordinary control flow, not an exception — matching `request`'s contract.
    const s4 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const bad = applySignIn(s4, envelope(401, null, 'Wrong credentials'))

    report(bad._type === 'rejected', 'login: a non-2xx is rejected, not thrown')
    report(bad._type === 'rejected' && bad.message === 'Wrong credentials', 'login: with the server message')
    report(bad._type === 'rejected' && bad.status === 401, 'login: and the status')
    report(!s4.state().isLoggedIn, 'login: a rejection leaves the session alone')

    // A non-2xx carrying a SUCCESS-SHAPED body must still be rejected. Found by mutation: every
    // rejection test above passes `data: null`, so the null guard caught them and the STATUS check
    // was never exercised on its own. A server answering 401 with a body would have logged the user
    // in.
    const s4b = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const liar = applySignIn(s4b, envelope(401, success))

    report(liar._type === 'rejected', 'login: a non-2xx is rejected even when it carries a body')
    report(!s4b.state().isLoggedIn, 'login: and such a response creates no session')

    // A 2xx with no data is still no session — a proxy or an empty envelope.
    const s5 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const empty = applySignIn(s5, envelope(200, null))
    report(empty._type === 'rejected', 'login: a 2xx with null data is rejected, not a crash')

    // A rejection with no messages must not invent one.
    const s6 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const quiet = applySignIn(s6, envelope(500, null))
    report(quiet._type === 'rejected' && quiet.message === null, 'login: no message means null, not ""')

    // 4. The async form, which is what an app actually writes.
    const s7 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const awaited = await completeSignIn(s7, Promise.resolve(envelope(200, success)))

    report(awaited._type === 'signed-in', 'login: completeSignIn awaits the call')
    report(s7.state().isLoggedIn, 'login: and applies it')

    // 5. A variant this SDK does not know — a newer server against a cached bundle, MFA being the
    //    obvious next one. The switch used to fall through and return `undefined` through a
    //    signature promising an outcome, so the documented `switch (outcome._type)` threw. Inside
    //    startAutoRefresh that throw was swallowed by its own error handler, leaving the refresher
    //    silently dead and the user "randomly logged out" at expiry.
    const s8 = new AuthSession<{ roles?: string[] }>(inMemorySession())
    const unknown = applySignIn(s8, envelope(200, { _type: 'mfa-required', challenge: 'x' } as never))

    report(unknown?._type === 'rejected', 'login: an unknown sign-in variant is rejected, not undefined')
    report(!s8.state().isLoggedIn, 'login: and creates no session')
}

/**
 * Auto-refresh.
 *
 * Driven by an INJECTED clock and timer, so this executes the real scheduling logic without waiting.
 * A test that slept would either be slow or flaky; this is neither.
 */
async function checkAutoRefresh(report: Report): Promise<void> {
    /** A controllable timer: `fire()` runs whatever is currently scheduled. */
    function fakeTimers() {
        let pending: (() => void) | null = null
        let cleared = 0

        return {
            setTimer: (fn: () => void) => {
                pending = fn
                return 1
            },
            clearTimer: () => {
                cleared += 1
                pending = null
            },
            fire: () => {
                const fn = pending
                pending = null
                fn?.()
            },
            cleared: () => cleared,
            armed: () => pending !== null,
        }
    }

    const success = (token: string) => ({
        status: { value: 200, description: 'OK' },
        data: {
            _type: 'success' as const,
            session: { _type: 'bearer' as const, token },
            permissions: { roles: ['ops'] },
            expiresAt: { ts: 2_000_000_000_000 },
            userId: 'u-1',
        },
        messages: null,
    })

    // 1. Not expiring — no refresh, but still re-armed.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'a' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 2_000_000_000_000 } })

        let calls = 0
        startAutoRefresh(s, () => { calls += 1; return Promise.resolve(success('b')) }, {
            leadMs: 1_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        report(calls === 0, 'refresh: a session far from expiry is not refreshed')
        report(t.armed(), 'refresh: and the schedule is re-armed anyway')
    }

    // 2. Expiring — refreshes, and the new token lands in the session.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        startAutoRefresh(s, () => Promise.resolve(success('new')), {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        await Promise.resolve()
        await Promise.resolve()
        await Promise.resolve()

        report(s.state().token === 'new', 'refresh: an expiring session is refreshed and updated')
    }

    // 3. A session with NO expiry is never refreshed — `exp` is optional, and such a token does not
    //    expire server-side either.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'a' }, permissions: { roles: ['ops'] } })

        let calls = 0
        startAutoRefresh(s, () => { calls += 1; return Promise.resolve(success('b')) }, {
            leadMs: Number.MAX_SAFE_INTEGER, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        report(calls === 0, 'refresh: a session with no expiry is never refreshed')
    }

    // 4. A rejected refresh reports but does NOT sign the user out — that is app policy.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        let failed = 0
        startAutoRefresh(
            s,
            () => Promise.resolve({ status: { value: 401, description: 'no' }, data: null, messages: null }),
            {
                leadMs: 120_000, now: () => 1_000_000_000_000,
                setTimer: t.setTimer, clearTimer: t.clearTimer,
                onFailed: () => { failed += 1 },
            },
        )

        t.fire()
        await Promise.resolve()
        await Promise.resolve()
        await Promise.resolve()

        report(failed === 1, 'refresh: a rejected refresh calls onFailed')
        report(s.state().isLoggedIn, 'refresh: and does NOT sign the user out — that is app policy')
    }

    // 5. A THROWN refresh (network down) must not kill the session or the schedule.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        startAutoRefresh(s, () => Promise.reject(new Error('offline')), {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        await Promise.resolve()
        await Promise.resolve()
        await Promise.resolve()

        report(s.state().isLoggedIn, 'refresh: a network failure does not log the user out')
        report(t.armed(), 'refresh: and the schedule survives it')
    }

    // 6. Refreshes must NOT overlap. Found by mutation: every scenario above fires the timer once,
    //    so dropping the in-flight guard changed nothing. Two racing refreshes would have one write
    //    a stale session last.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        let calls = 0
        // A HOLDER, not a `let`: TypeScript narrows a bare local to `null` because it cannot see the
        // assignment happening inside the Promise executor, so `release?.(...)` reads as uncallable.
        const box: { release: ((v: ReturnType<typeof success>) => void) | null } = { release: null }

        startAutoRefresh(s, () => {
            calls += 1
            return new Promise<ReturnType<typeof success>>((resolve) => { box.release = resolve })
        }, {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        await Promise.resolve()
        t.fire()
        await Promise.resolve()

        report(calls === 1, 'refresh: a second tick during an in-flight refresh does not start another')

        box.release?.(success('new'))
        await Promise.resolve()
        await Promise.resolve()
        await Promise.resolve()
        report(s.state().token === 'new', 'refresh: and the in-flight one still lands')
    }

    // 7. A refresh that resolves AFTER stop() must not touch the session. Found by mutation: the
    //    earlier stop test could not see this, because clearing the timer alone already prevented
    //    any further tick.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        const box: { release: ((v: ReturnType<typeof success>) => void) | null } = { release: null }
        const stop = startAutoRefresh(s, () =>
            new Promise<ReturnType<typeof success>>((resolve) => { box.release = resolve }), {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        await Promise.resolve()
        stop()
        box.release?.(success('late'))
        await Promise.resolve()
        await Promise.resolve()
        await Promise.resolve()

        report(s.state().token === 'old', 'refresh: a refresh resolving after stop() is discarded')
    }

    // 8. A thrown refresh must be CAUGHT, not merely survivable. Found by mutation: removing the
    //    catch left every assertion green, because an unhandled rejection does not fail a check.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        let unhandled = 0
        const onUnhandled = () => { unhandled += 1 }
        process.on('unhandledRejection', onUnhandled)

        startAutoRefresh(s, () => Promise.reject(new Error('offline')), {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        await new Promise((r) => setTimeout(r, 10))
        process.off('unhandledRejection', onUnhandled)

        report(unhandled === 0, 'refresh: a thrown refresh is CAUGHT, not left unhandled')
    }

    // 9. stop() really stops.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 'old' }, permissions: { roles: ['ops'] }, expiresAt: { ts: 1_000_000_060_000 } })

        let calls = 0
        const stop = startAutoRefresh(s, () => { calls += 1; return Promise.resolve(success('new')) }, {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        stop()
        report(t.cleared() === 1, 'refresh: stop clears the pending timer')

        t.fire()
        report(calls === 0, 'refresh: and nothing runs afterwards')
    }

    // 10. signOut() DURING an in-flight refresh. `stop()` is a different event and an app is not
    //     obliged to call it from its sign-out handler, so `stopped` alone never covered this.
    //     Before the generation check, the landing response signed the user back in AND wrote a
    //     fresh full-TTL token to storage on a machine they had just logged out of.
    {
        const t = fakeTimers()
        const store = inMemorySession()
        const s = new AuthSession<{ roles?: string[] }>(store)
        s.signedIn({
            session: { _type: 'bearer', token: 'old' },
            permissions: { roles: ['ops'] },
            expiresAt: { ts: 1_000_000_060_000 },
        })

        let land: (() => void) | null = null
        startAutoRefresh(s, () => new Promise((resolve) => { land = () => resolve(success('FRESH')) }), {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        s.signOut()
        report(!s.state().isLoggedIn, 'refresh: signOut during an in-flight refresh logs out')

        land!()
        await new Promise((r) => setTimeout(r, 0))

        report(!s.state().isLoggedIn, 'refresh: and the landing refresh does NOT resurrect the session')
        report(store.read() === null, 'refresh: nor write a fresh token back to storage')
    }

    // 11. The nastier half of the same bug: a DIFFERENT user signs in during the round trip. Here
    //     `isLoggedIn` is true again, so only a generation check can tell the sessions apart —
    //     otherwise user A's token, permissions and id land in user B's browser.
    {
        const t = fakeTimers()
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({
            session: { _type: 'bearer', token: 'userA' },
            permissions: { roles: ['admin'] },
            expiresAt: { ts: 1_000_000_060_000 },
            userId: 'userA',
        })

        let land: (() => void) | null = null
        startAutoRefresh(s, () => new Promise((resolve) => { land = () => resolve(success('userA-NEW')) }), {
            leadMs: 120_000, now: () => 1_000_000_000_000, setTimer: t.setTimer, clearTimer: t.clearTimer,
        })

        t.fire()
        s.signOut()
        s.signedIn({
            session: { _type: 'bearer', token: 'userB' },
            permissions: { roles: ['viewer'] },
            userId: 'userB',
        })

        land!()
        await new Promise((r) => setTimeout(r, 0))

        report(s.state().userId === 'userB', "refresh: a superseded refresh does not overwrite ANOTHER user's session")
        report(s.state().token === 'userB', 'refresh: and their token stays theirs')
    }
}

/**
 * The ACL loader.
 *
 * The subtle part is not the happy path — it is that a failure with a previous matrix must KEEP it
 * and stay logged in, while a failure with nothing must give up. Those two look identical until you
 * write a test that has one and a test that has none.
 */
async function checkAclLoader(report: Report): Promise<void> {
    const matrix = { entries: [{ method: 'GET', uri: '/x', level: 'Granted' as const }] }
    const ok = { status: { value: 200, description: 'OK' }, data: matrix, messages: null }
    const denied = { status: { value: 401, description: 'no' }, data: null, messages: null }
    const broken = { status: { value: 500, description: 'boom' }, data: null, messages: null }

    const loggedIn = () => {
        const s = new AuthSession<{ roles?: string[] }>(inMemorySession())
        s.signedIn({ session: { _type: 'bearer', token: 't' }, permissions: { roles: ['ops'] } })
        return s
    }

    /** Runs every scheduled retry immediately, so backoff costs no wall-clock. */
    const nowTimer = (fn: () => void) => { fn(); return 1 }

    // 1. No session — nothing to load, and no request is made.
    {
        let calls = 0
        const l = new AclLoader(new AuthSession(inMemorySession()), () => { calls += 1; return Promise.resolve(ok) })
        l.load()
        report(l.state()._type === 'absent' && calls === 0, 'aclLoader: no session means no fetch')
    }

    // 2. Happy path, and the LOADING state is actually published — a view that skips it renders
    //    controls as denied while the matrix is in flight.
    {
        const seen: AclState['_type'][] = []
        const l = new AclLoader(loggedIn(), () => Promise.resolve(ok))
        l.subscribe((s) => seen.push(s._type))
        l.load()
        await Promise.resolve(); await Promise.resolve(); await Promise.resolve()

        report(equal(seen, ['absent', 'loading', 'ready']), 'aclLoader: absent -> loading -> ready', seen.join(' '))
        report(l.acl().canAccess({ method: 'GET', uri: '/x', isPublic: false }), 'aclLoader: the matrix is usable')
    }

    // 3. 401 gives up WITHOUT retrying — the session is gone, retrying only delays it.
    {
        let calls = 0
        let reason: string | null = null
        const l = new AclLoader(loggedIn(), () => { calls += 1; return Promise.resolve(denied) }, {
            setTimer: nowTimer, onUnavailable: (r) => { reason = r },
        })
        l.load()
        await Promise.resolve(); await Promise.resolve(); await Promise.resolve()

        report(calls === 1, 'aclLoader: a 401 is not retried')
        report(reason === 'rejected', 'aclLoader: and reports rejected')
        report(l.state()._type === 'absent', 'aclLoader: leaving nothing')
    }

    // 4. A transport failure IS retried, then gives up with nothing.
    {
        let calls = 0
        let reason: string | null = null
        const l = new AclLoader(loggedIn(), () => { calls += 1; return Promise.reject(new Error('offline')) }, {
            attempts: 3, setTimer: nowTimer, onUnavailable: (r) => { reason = r },
        })
        l.load()
        for (let i = 0; i < 20; i++) await Promise.resolve()

        report(calls === 3, 'aclLoader: a transport failure is retried to the attempt limit', String(calls))
        report(reason === 'exhausted', 'aclLoader: then gives up as exhausted')
    }

    // 5. THE rule: a failure with a PREVIOUS matrix keeps it and never reports unavailable.
    {
        let fail = false
        let reason: string | null = null
        const l = new AclLoader(loggedIn(), () => (fail ? Promise.resolve(broken) : Promise.resolve(ok)), {
            attempts: 2, setTimer: nowTimer, onUnavailable: (r) => { reason = r },
        })

        l.load()
        for (let i = 0; i < 10; i++) await Promise.resolve()
        report(l.state()._type === 'ready', 'aclLoader: first load succeeds')

        fail = true
        l.load()
        for (let i = 0; i < 20; i++) await Promise.resolve()

        report(l.state()._type === 'ready', 'aclLoader: a failed RE-load keeps the stale matrix')
        report(reason === null, 'aclLoader: and never reports unavailable — nothing to sign out for')
        report(
            l.acl().canAccess({ method: 'GET', uri: '/x', isPublic: false }),
            'aclLoader: the stale matrix still answers',
        )
    }

    // 6. A 401 on a RE-load also keeps the stale matrix. Same rule; the session's health is the
    //    next real API call's business, not the ACL fetch's.
    {
        let fail = false
        let reason: string | null = null
        const l = new AclLoader(loggedIn(), () => (fail ? Promise.resolve(denied) : Promise.resolve(ok)), {
            setTimer: nowTimer, onUnavailable: (r) => { reason = r },
        })
        l.load()
        for (let i = 0; i < 10; i++) await Promise.resolve()
        fail = true
        l.load()
        for (let i = 0; i < 10; i++) await Promise.resolve()

        report(l.state()._type === 'ready', 'aclLoader: a 401 on re-load keeps the stale matrix')
        report(reason === null, 'aclLoader: and does not report unavailable')
    }

    // 7. Concurrent loads do not double-fetch.
    {
        let calls = 0
        const l = new AclLoader(loggedIn(), () => { calls += 1; return Promise.resolve(ok) }, { setTimer: nowTimer })
        l.load()
        l.load()
        await Promise.resolve(); await Promise.resolve()
        report(calls === 1, 'aclLoader: a second load while in flight is ignored')
    }

    // 8. clear() drops it — a matrix outliving its session is a stale grant.
    {
        const l = new AclLoader(loggedIn(), () => Promise.resolve(ok), { setTimer: nowTimer })
        l.load()
        for (let i = 0; i < 10; i++) await Promise.resolve()
        l.clear()
        report(l.state()._type === 'absent', 'aclLoader: clear drops the matrix')
        report(l.acl().isDenied({ method: 'GET', uri: '/x', isPublic: false }), 'aclLoader: and denies afterwards')
    }

    // 9. clear() while a load is IN FLIGHT — check 8 drains the promise first, so it never covered
    //    this. Two failures used to follow: the pending fetch republished `ready` after the session
    //    ended, and `inFlight` stayed true so the next user's load() was dropped and never re-armed.
    //    The matrix is withheld data (the server omits Denied rows so it does not disclose the API
    //    surface a caller cannot reach), so publishing A's into B's session is a disclosure.
    {
        const usersMatrix = { entries: [{ method: 'DELETE', uri: '/admin/users', level: 'Granted' as const }] }
        let calls = 0
        let landA: (() => void) | null = null

        const l = new AclLoader(loggedIn(), () => {
            calls += 1
            if (calls === 1) {
                return new Promise((resolve) => {
                    landA = () => resolve({ status: { value: 200, description: 'OK' }, data: usersMatrix, messages: null })
                })
            }
            return Promise.resolve(ok)
        }, { setTimer: nowTimer })

        l.load()                    // user A, in flight
        l.clear()                   // app clears on sign-out
        report(l.state()._type === 'absent', 'aclLoader: clear during an in-flight load still drops it')

        l.load()                    // user B signs in
        report(calls === 2, "aclLoader: and does NOT swallow the next user's load")

        landA!()                    // A's response finally arrives
        for (let i = 0; i < 10; i++) await Promise.resolve()

        report(
            l.acl().isDenied({ method: 'DELETE', uri: '/admin/users', isPublic: false }),
            "aclLoader: a superseded response never becomes the next session's matrix",
        )
        report(l.acl().canAccess({ method: 'GET', uri: '/x', isPublic: false }), "aclLoader: user B's own matrix loaded")
    }

    // 10. A subscriber that THROWS must not look like a failed fetch. With a trailing `.catch`, a
    //     component whose render handler threw drove the loader through its whole retry schedule
    //     and into onUnavailable('exhausted') — which apps are told to wire to signOut(). A render
    //     bug became a forced logout.
    {
        let calls = 0
        let unavailable = 0
        const l = new AclLoader(loggedIn(), () => { calls += 1; return Promise.resolve(ok) }, {
            setTimer: nowTimer,
            onUnavailable: () => { unavailable += 1 },
        })

        l.subscribe((s) => { if (s._type === 'ready') throw new Error('render blew up') })

        const onUnhandled = () => {}
        process.on('unhandledRejection', onUnhandled)
        l.load()
        for (let i = 0; i < 10; i++) await Promise.resolve()
        process.off('unhandledRejection', onUnhandled)

        report(calls === 1, 'aclLoader: a throwing subscriber does not trigger a retry storm')
        report(unavailable === 0, 'aclLoader: nor a forced sign-out')
    }
}

/**
 * The aggregation registry's rendered output.
 *
 * Executed, not just compiled. The interesting failure is a route table that type-checks and then
 * fails to LOAD — a lazy `import()` naming a component nobody emitted resolves at compile time
 * against a path string and blows up at run time, in the consuming app, on navigation.
 */
async function checkMount(report: Report): Promise<void> {
    // 1. Sorted by path, so the file is stable across runs. `--check` compares content, and an
    //    unstable order would report drift that is not real.
    report(
        equal(routes.map((r) => r.path), ['/insights', '/insights/details', '/login']),
        'mount: routes are path-sorted and stable',
        routes.map((r) => r.path).join(', '),
    )

    // 2. requiresAuth is carried per route — the router guard's whole input.
    const login = routes.find((r) => r.path === '/login')
    const insights = routes.find((r) => r.path === '/insights')

    report(login?.meta.requiresAuth === false, 'mount: a public page is not gated')
    report(insights?.meta.requiresAuth === true, 'mount: a protected page is')

    // 3. THE check. Every component must resolve to the RIGHT module.
    //
    //    Asserting merely "not undefined" is too weak — it passes for `() => Promise.resolve(null)`,
    //    i.e. for an emitter that stopped importing anything at all. Measured: that mutant survived
    //    until this compared identities. The fixture stubs each export their own `name`.
    const expectedNames: Record<string, string> = {
        '/login': 'LoginPage',
        '/insights': 'InsightsPage',
        '/insights/details': 'InsightsDetails',
    }

    for (const route of routes) {
        try {
            const loaded = (await route.component()) as { name?: string } | null
            const want = expectedNames[route.path]

            report(
                loaded?.name === want,
                `mount: ${route.path} lazily loads ITS OWN component`,
                `got ${String(loaded?.name)}, want ${String(want)}`,
            )
        } catch (e) {
            report(false, `mount: ${route.path} lazily loads ITS OWN component`, (e as Error).message)
        }
    }

    // 4. Nav is a SUBSET, ordered independently of the route table.
    report(
        equal(navItems.map((n) => n.label), ['Insights', 'Sign in']),
        'mount: nav is in declared order, not path order',
        navItems.map((n) => n.label).join(', '),
    )
    report(
        navItems.every((n) => routes.some((r) => r.path === n.path)),
        'mount: every nav entry points at a real route',
    )
    report(
        !navItems.some((n) => n.path === '/insights/details'),
        'mount: a route with no nav entry stays out of the menu',
    )
    report(navItems.find((n) => n.label === 'Insights')?.icon === 'gauge', 'mount: nav carries its icon')
    report(navItems.find((n) => n.label === 'Sign in')?.icon === null, 'mount: and null when it has none')

    // 4b. ACCESS GATING. `requires` is baked in at generation time, and the whole reason it exists
    //     is that `SdkNavItem` used to carry nothing identifying the routes a page calls — so an
    //     ordinary operator saw a menu entry whose every call then 403'd.
    //
    //     `acl.canAccess` takes runtime/route.ts's `RouteRef`, and `requires` holds mount.ts's
    //     `SdkApiRouteRef`. NEITHER file imports the other — mount.ts is emitted unconditionally
    //     while runtime modules ship only when something imports them — so this line compiling at
    //     all is the only proof the two still describe the same thing. It is a tsc assertion first
    //     and a runtime one second.
    const visible = (acl: ApiAcl): string[] =>
        navItems.filter((n) => n.requires.every((r) => acl.canAccess(r))).map((n) => n.label)

    const mixed = new ApiAcl({
        entries: [
            { method: 'GET', uri: '/api/fx/talks/{id}', level: 'Granted' },
            { method: 'POST', uri: '/api/fx/status', level: 'Denied' },
        ],
    })

    report(
        equal(visible(mixed), ['Sign in']),
        'mount: one DENIED requirement hides the entry',
        visible(mixed).join(', '),
    )

    // The same fixture under ANY shows Insights, which is what makes the assertion above real
    // rather than a restatement of the fixture. Swap `every` for `some` and this pair disagrees.
    report(
        navItems.filter((n) => n.requires.some((r) => mixed.canAccess(r))).length === 2,
        'mount: ...and ANY would have shown it, so ALL is genuinely what is asserted',
    )

    // PARTIAL is access: the route is callable and the server checks the arguments. Gating it out
    // would hide a page from a user who may use it on their own resources.
    const partial = new ApiAcl({
        entries: [
            { method: 'GET', uri: '/api/fx/talks/{id}', level: 'Granted' },
            { method: 'POST', uri: '/api/fx/status', level: 'Partial' },
        ],
    })

    report(
        equal(visible(partial), ['Insights', 'Sign in']),
        'mount: every requirement accessible shows the entry, Partial included',
        visible(partial).join(', '),
    )

    // An anonymous visitor has NO matrix. The public requirement short-circuits; the rest does not.
    report(
        equal(visible(ApiAcl.empty), ['Sign in']),
        'mount: an anonymous visitor keeps a PUBLIC-gated entry and loses the others',
        visible(ApiAcl.empty).join(', '),
    )

    // 5. mountAll over a stand-in target. A real vue-router `Router` satisfies MountTarget
    //    structurally — that is what keeps this module, and this harness, free of Vue.
    const added: SdkRoute[] = []
    mountAll({ addRoute: (route) => added.push(route) })

    report(added.length === routes.length, 'mount: mountAll adds every route')
    report(
        equal(added.map((r) => r.path), routes.map((r) => r.path)),
        'mount: and preserves their order',
    )

    // 6. Selective mounting is possible, i.e. the bulk helper is not a funnel.
    const some: SdkRoute[] = []
    const target = { addRoute: (route: SdkRoute) => some.push(route) }
    for (const route of routes.filter((r) => r.meta.requiresAuth)) target.addRoute(route)

    report(some.length === 2, 'mount: routes can be filtered and mounted individually')
}

/**
 * The stream path's own `credentials`.
 *
 * Separate from the transport checks because a stream does NOT go through `HttpTransport` — it calls
 * `fetch` directly — so nothing the transport learns applies to it, and a caller who needs cookies on
 * a stream has no other way to ask for them.
 */
async function checkSseCredentials(report: Report): Promise<void> {
    let seen: RequestInit | undefined

    const fake: typeof fetch = (_url, init) => {
        seen = init
        return Promise.resolve(
            new Response('data: hi\n\n', {
                status: 200,
                headers: { 'Content-Type': 'text/event-stream' },
            }),
        )
    }

    const drain = async (options: Record<string, unknown>) => {
        for await (const _ of sseStream('http://x/stream', { fetchImpl: fake, ...options })) break
    }

    await drain({})
    report(
        !('credentials' in (seen ?? {})),
        'sse: omits credentials entirely when unset',
        String(seen !== undefined && 'credentials' in seen),
    )

    await drain({ credentials: 'include' })
    report(seen?.credentials === 'include', 'sse: passes credentials through when set')

    // Through `stream(config, ...)`, which is what a generated member calls.
    const config = sdkConfig('http://x', fetchTransport(fake))
    for await (const _e of stream(config, '/s', {}, { fetchImpl: fake, credentials: 'include' })) break
    report(seen?.credentials === 'include', 'sse: and survives the generated `stream()` wrapper')
}

function checkSseParser(report: Report): void {
    const simple = new SseParser().push('data: hello\n\n')

    report(
        equal(simple, [{ event: 'message', data: 'hello' }]),
        'sse: dispatches a frame and defaults the event type to "message"',
    )

    // Frames arriving split across reads is the normal case, not an edge case.
    const split = new SseParser()

    report(
        split.push('event: tick\ndata: a').length === 0 &&
            equal(split.push('\ndata: b\n\n'), [{ event: 'tick', data: 'a\nb' }]),
        'sse: joins a frame split across chunks and joins multiple data lines',
    )

    // A CRLF split down the middle must stay ONE terminator. Read as two, the LF starting the next
    // chunk looks like a blank line and cuts the frame in half — so this needs a frame that continues
    // past the split. Ending it right there instead would pass either way: the spurious blank line
    // dispatches nothing, because a frame with no data is dropped.
    const crlf = new SseParser()

    report(
        crlf.push('data: a\r').length === 0 &&
            equal(crlf.push('\ndata: b\n\n'), [{ event: 'message', data: 'a\nb' }]),
        'sse: treats a CRLF split across chunks as one terminator',
    )

    report(
        equal(new SseParser().push(': keep-alive\n\ndata: real\n\n'), [{ event: 'message', data: 'real' }]),
        'sse: ignores comments and does not dispatch a frame with no data',
    )

    report(
        equal(new SseParser().push('id: 7\nretry: 500\ndata: x\n\ndata: y\n\n'), [
            { event: 'message', data: 'x', id: '7', retry: 500 },
            { event: 'message', data: 'y', id: '7', retry: 500 },
        ]),
        'sse: carries id and retry forward to later events, per spec',
    )

    report(
        equal(new SseParser().push('event: tick\ndata: a\n\ndata: b\n\n'), [
            { event: 'tick', data: 'a' },
            { event: 'message', data: 'b' },
        ]),
        'sse: resets the event type after each frame',
    )

    report(
        equal(new SseParser().push('data:no-space\n\n'), [{ event: 'message', data: 'no-space' }]),
        'sse: strips at most one space after the colon',
    )
}

/**
 * Runs every runtime check, reporting through [report].
 *
 * Each group is isolated: a check that THROWS is reported as a failure and the rest still run. Without
 * that, a single regression aborts the process and every later check silently goes unrun — which is
 * exactly what happened while mutation-testing this file.
 */
export async function verifyRuntime(report: Report, generatedDir: string): Promise<void> {
    const groups: Array<[string, (report: Report) => void | Promise<void>]> = [
        ['apiResponse', (r) => checkApiResponse(r, generatedDir)],
        ['buildUrl', checkBuildUrl],
        ['transport', checkTransport],
        ['request', checkRequest],
        ['generatedClient', checkGeneratedClient],
        ['sse', checkSseParser],
        ['sseCredentials', checkSseCredentials],
        ['routeAndAcl', checkRouteAndAcl],
        ['authSession', checkAuthSession],
        ['sessionRefusal', checkSessionRefusal],
        ['mount', checkMount],
        ['loginFlow', checkLoginFlow],
        ['autoRefresh', checkAutoRefresh],
        ['aclLoader', checkAclLoader],
    ]

    for (const [name, check] of groups) {
        try {
            await check(report)
        } catch (e) {
            report(false, `${name}: threw`, (e as Error).message.split('\n')[0])
        }
    }
}
