// Chrome ignores history updates past a rate limit (about 200 pushState / replaceState calls in 10 seconds), and the
// routing specs together come close to it: an ignored pushState fails a spec that did nothing wrong (ULTRA-00203).
// The switch lifts that limit for this module's browser tests only.
config.customLaunchers = config.customLaunchers || {};
config.customLaunchers.ChromeHeadlessNoHistoryThrottle = {
    base: 'ChromeHeadless',
    flags: ['--disable-ipc-flooding-protection'],
};
config.browsers = ['ChromeHeadlessNoHistoryThrottle'];
