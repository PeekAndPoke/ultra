<script setup lang="ts">
/**
 * One record: the overview, then a tab per collector slice.
 *
 * ## The tab registry is OPEN, and that is the point
 *
 * `collectors` is an open envelope so an app-defined collector is possible at all. A key with no
 * registered component therefore is NOT an error -- it renders through `JsonTree`.
 *
 * ## The graphs are fetched only when a tab asks, and cached for the page
 *
 * The `kontainer` and `vault` tabs draw graphs from two endpoints. `InsightsPage` provides one graph source
 * for its whole lifetime (`InsightsGraphSource` says what it caches); mounted without it, this page
 * provides its own.
 *
 * ## Why the headline is repeated here
 *
 * A `BRIEF` record has no collectors at all, so a detail page reached by deep link rather than from
 * the list would otherwise be an empty envelope with no way to tell it from a record that genuinely
 * collected nothing. `method`/`path`/`status` on the record itself are what distinguish them.
 *
 * Imports assume the emitted layout -- SDK root at `<out>/`, these files at `<out>/insights/`.
 */
import { Boxes, CloudDownload, CloudUpload, Compass, Cpu, Database, Gauge, List, Settings, User } from '@lucide/vue'
import { computed, ref, watch } from 'vue'
import type { Component, Ref } from 'vue'
import type { FunktorInsightsClient } from '../api/funktorInsightsClient.ts'
import type { InsightsCollectorSlice, InsightsRecord, InsightsRecordRef } from '../models.ts'
import { isSuccess } from '../runtime/apiResponse.ts'
import { toDate } from '../runtime/datetime.ts'
import FactList from '../ui/FactList.vue'
import JsonTree from '../ui/JsonTree.vue'
import { toneForStatus } from '../ui/types.ts'
import type { Fact } from '../ui/types.ts'
import StatStrip from '../ui/StatStrip.vue'
import AppConfigTab from './AppConfigTab.vue'
import KontainerTab from './KontainerTab.vue'
import LogTab from './LogTab.vue'
import RequestTab from './RequestTab.vue'
import ResponseTab from './ResponseTab.vue'
import RoutingTab from './RoutingTab.vue'
import RuntimeTab from './RuntimeTab.vue'
import UserTab from './UserTab.vue'
import VaultTab from './VaultTab.vue'
import { createGraphSource, insightsRefusal, provideInsightsGraphs, useInsightsGraphsOrNull } from './graphs.ts'
import { buildFacts, readBuildInfo, readResponse, readRuntime, readVault, runtimeCells, vaultCells } from './slices.ts'

defineOptions({ name: 'InsightsDetailPage' })

const props = defineProps<{
    client: FunktorInsightsClient
    bucket: string
    file: string
}>()

/** Call-signature form, not the object map -- see the note in `InsightsListPage.vue`. */
const emit = defineEmits<{ (e: 'navigate', ref: InsightsRecordRef): void; (e: 'back'): void }>()

// Only when no ancestor provides one: `InsightsPage` does, so going back to the list and into another
// record reuses a graph already fetched. The client is read when a graph is first asked for.
if (useInsightsGraphsOrNull() === null) provideInsightsGraphs(createGraphSource(() => props.client))

/** Collector key to component. A key that is absent falls through to `JsonTree`. */
const TABS: Record<string, Component> = {
    request: RequestTab,
    response: ResponseTab,
    user: UserTab,
    routing: RoutingTab,
    log: LogTab,
    runtime: RuntimeTab,
    vault: VaultTab,
    kontainer: KontainerTab,
    'app-config': AppConfigTab,
}

/** Display names for the keys we know. An unknown key shows its raw key, which is the honest label. */
const TAB_LABELS: Record<string, string> = {
    request: 'Request',
    response: 'Response',
    user: 'User',
    routing: 'Routing',
    runtime: 'Runtime',
    log: 'Logs',
    vault: 'Database',
    kontainer: 'Kontainer',
    'app-config': 'Config',
}

/**
 * One icon per known tab, the old GUI's choice in Lucide (ULTRA-00190). An unknown key gets none: its raw key is
 * its label, and an icon would claim more than we know about it. Decorative: the label says it all.
 */
const TAB_ICONS: Record<string, Component> = {
    request: CloudUpload,
    response: CloudDownload,
    user: User,
    routing: Compass,
    runtime: Cpu,
    log: List,
    vault: Database,
    kontainer: Boxes,
    'app-config': Settings,
}

/** Annotated as `Ref<…>` -- see the note in `InsightsPage.vue`; the generic form breaks IntelliJ. */
const record: Ref<InsightsRecord | null> = ref(null)
const loading = ref(false)
const problem = ref<string | null>(null)
const activeKey = ref<string | null>(null)

async function load(): Promise<void> {
    loading.value = true
    problem.value = null

    try {
        const response = await props.client.insights.getRecord({ bucket: props.bucket, file: props.file })

        // A missing record is a 404 (`okOrNotFound(null)`), and so is every call while insights are off
        if (!isSuccess(response)) {
            problem.value = insightsRefusal(response, 'This record does not exist, or insights are not active on this server.')
            record.value = null
            return
        }

        // `data` is nullable on every envelope; this endpoint never sends a 2xx without a record
        record.value = response.data
        if (response.data === null) problem.value = 'The server sent no record.'

        // The Overview first, when the record has figures for it; else the first collector
        activeKey.value = hasOverview.value ? OVERVIEW_TAB : collectors.value[0]?.key ?? null
    } catch (error) {
        problem.value = error instanceof Error ? error.message : String(error)
        record.value = null
    } finally {
        loading.value = false
    }
}

watch(() => [props.bucket, props.file, props.client], load, { immediate: true })

const overview = computed<Fact[]>(() => {
    const value = record.value
    if (value === null) return []

    // The reason phrase lives in the `response` slice, not in the headline -- the old Overview showed it (D6).
    const response = readResponse(sliceFor('response'))
    const reason = response !== null && response.status === value.status ? response.statusDescription : null

    return [
        { key: 'Request', value: [value.method, value.path].filter((part) => part !== null).join(' ') || null, full: true },
        {
            key: 'Status',
            value: value.status === null ? null : reason === null ? value.status : `${value.status} ${reason}`,
            tone: toneForStatus(value.status),
        },
        { key: 'Duration', value: value.durationMs === null ? null : `${value.durationMs.toFixed(1)} ms` },
        { key: 'Recorded', value: value.recordedAt === null ? null : toDate(value.recordedAt).toLocaleString() },
        // The record's OWN build, which may be older than the running server's on the list page. Absent in BRIEF.
        ...(build.value === null ? [] : buildFacts(build.value)),
    ]
})

const build = computed(() => readBuildInfo(sliceFor('app-config')))

/**
 * The record's slices, or none.
 *
 * The template reads THIS rather than `record.collectors`, and every lookup below goes through an
 * annotated local with an explicitly typed callback parameter. All three shapes are equivalent to
 * TypeScript; IntelliJ resolves only this one. Measured -- the direct
 * `record.value?.collectors.find((s) => …)` form reports *"Argument types do not match parameters"*.
 */
const collectors = computed<InsightsCollectorSlice[]>(() => {
    const rec: InsightsRecord | null = record.value
    // Slices of removed collectors, still in older records, get no tab
    return rec === null ? [] : rec.collectors.filter((slice: InsightsCollectorSlice) => !RETIRED_SLICES.has(slice.key))
})

/** The Overview tab's key; `#` keeps it apart from every collector key. */
const OVERVIEW_TAB = '#overview'

/** Keys of collectors that no longer exist; older records still carry their slices. */
const RETIRED_SLICES: ReadonlySet<string> = new Set(['template'])

const activeSlice = computed<InsightsCollectorSlice | null>(() => {
    return collectors.value.find((slice: InsightsCollectorSlice) => slice.key === activeKey.value) ?? null
})

function sliceFor(key: string): unknown {
    return collectors.value.find((slice: InsightsCollectorSlice) => slice.key === key)?.data ?? null
}

/**
 * The Database and Runtime strips, inlined into Overview.
 *
 * The old GUI showed these two here as well as in their own tabs -- they are the figures worth seeing
 * without choosing a tab first. Empty when the collector is absent, which is normal for a BRIEF record.
 */
const overviewVault = computed(() => {
    const parsed = readVault(sliceFor('vault'))
    return parsed === null ? [] : vaultCells(parsed)
})

const overviewRuntime = computed(() => {
    const parsed = readRuntime(sliceFor('runtime'))
    return parsed === null ? [] : runtimeCells(parsed)
})

/** Whether the record has figures for the Overview tab: the database and runtime strips. */
const hasOverview = computed<boolean>(() => overviewVault.value.length > 0 || overviewRuntime.value.length > 0)

/** `Object.hasOwn` for the reason given at {@link tabFor}. */
function iconFor(key: string): Component | null {
    return Object.hasOwn(TAB_ICONS, key) ? TAB_ICONS[key] : null
}

function labelFor(key: string): string {
    return Object.hasOwn(TAB_LABELS, key) ? TAB_LABELS[key] : key
}

/**
 * The tab registered for a collector key, or null.
 *
 * `Object.hasOwn`, not `TABS[key]`: a plain object literal resolves through `Object.prototype`, so a
 * collector keyed `constructor`, `toString` or `__proto__` would return a truthy non-component, pass the
 * `v-if` and break the panel instead of falling through to `JsonTree`. Collector keys are declared by
 * whoever writes the collector, including an application, so they are not a closed set.
 */
function tabFor(key: string): Component | null {
    return Object.hasOwn(TABS, key) ? TABS[key] : null
}
</script>

<template>
    <div class="fk-root fk-insights">
        <!-- The record's head in one box: the toolbar and the facts; the tabs below it -->
        <div class="fk-insights__head">
            <div class="fk-toolbar">
                <button type="button" class="fk-button" @click="emit('back')">Back to list</button>
                <span class="fk-toolbar__spacer"></span>
                <button
                    type="button"
                    class="fk-button"
                    :disabled="!record?.previous"
                    @click="record?.previous && emit('navigate', record.previous)"
                >
                    Previous
                </button>
                <button
                    type="button"
                    class="fk-button"
                    :disabled="!record?.next"
                    @click="record?.next && emit('navigate', record.next)"
                >
                    Next
                </button>
            </div>

            <div v-if="problem !== null" class="fk-notice fk-notice--error">{{ problem }}</div>
            <div v-else-if="loading" class="fk-empty">Loading...</div>

            <FactList v-else-if="record !== null" :facts="overview" />
        </div>

        <template v-if="problem === null && !loading && record !== null">
            <div v-if="collectors.length === 0" class="fk-empty">
                This record collected nothing -- it was recorded in BRIEF mode.
            </div>

            <template v-else>
                <nav class="fk-tabs">
                    <button
                        v-if="hasOverview"
                        type="button"
                        class="fk-tabs__tab"
                        :class="{ 'fk-tabs__tab--active': activeKey === OVERVIEW_TAB }"
                        :aria-selected="activeKey === OVERVIEW_TAB"
                        @click="activeKey = OVERVIEW_TAB"
                    >
                        <Gauge class="fk-tabs__icon" :size="14" aria-hidden="true" />
                        Overview
                    </button>
                    <button
                        v-for="slice in collectors"
                        :key="slice.key"
                        type="button"
                        class="fk-tabs__tab"
                        :class="{ 'fk-tabs__tab--active': slice.key === activeKey }"
                        :aria-selected="slice.key === activeKey"
                        @click="activeKey = slice.key"
                    >
                        <component :is="iconFor(slice.key)" v-if="iconFor(slice.key)" class="fk-tabs__icon" :size="14" aria-hidden="true" />
                        {{ labelFor(slice.key) }}
                    </button>
                </nav>

                <section v-if="activeKey === OVERVIEW_TAB" class="fk-tabs__panel">
                    <section v-if="overviewVault.length > 0" class="fk-section">
                        <h4 class="fk-section__title">Database</h4>
                        <StatStrip :cells="overviewVault" />
                    </section>

                    <section v-if="overviewRuntime.length > 0" class="fk-section">
                        <h4 class="fk-section__title">Runtime</h4>
                        <StatStrip :cells="overviewRuntime" />
                    </section>
                </section>

                <section v-else-if="activeSlice !== null" class="fk-tabs__panel">
                    <component :is="tabFor(activeSlice.key)" v-if="tabFor(activeSlice.key)" :data="activeSlice.data" />
                    <!-- No tab for this key: an app-defined collector, or one not built yet. -->
                    <JsonTree v-else :value="activeSlice.data" :expand-depth="2" />
                </section>
            </template>
        </template>
    </div>
</template>
