/* SPDX-License-Identifier: GPL-3.0-or-later */
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const { mkdtempSync, readFileSync, rmSync, writeFileSync } = require('node:fs');
const { tmpdir } = require('node:os');
const { join } = require('node:path');
const { pathToFileURL } = require('node:url');

async function reachable(locator) {
    await locator.scrollIntoViewIfNeeded();
    assert(await locator.evaluate(element => {
        const rect = element.getBoundingClientRect();
        // Inset corners avoid testing the transparent edge of rounded controls.
        return [[0.15, 0.25], [0.85, 0.25], [0.15, 0.75], [0.85, 0.75], [0.5, 0.5]]
            .every(([x, y]) => element.contains(document.elementFromPoint(
                rect.left + rect.width * x, rect.top + rect.height * y
            )));
    }), `Important control is clipped or covered: ${locator}`);
}

async function checkPage(context, url, theme) {
    const page = await context.newPage();
    page.setDefaultTimeout(4000);
    const problems = [];
    page.on('pageerror', error => problems.push(error.message));
    page.on('console', message => {
        if (message.type() === 'error') problems.push(message.text());
    });
    page.on('websocket', socket => problems.push(`External WebSocket: ${socket.url()}`));
    await page.route('**/*', route => {
        const requested = route.request().url();
        if (requested === url && route.request().isNavigationRequest()) return route.continue();
        problems.push(`External request: ${requested}`);
        return route.abort();
    });
    try {
        await page.goto(url, { waitUntil: 'load' });
        await page.evaluate(() => document.fonts.ready);
        assert.deepEqual(problems, [], 'Errors or external requests at startup');
        const find = selector => page.locator(selector);
        const click = selector => find(selector).click();
        await click(`#${theme}`);
        assert.equal(await find('#box').evaluate(element => element.classList.contains('day')), theme === 'day');
        assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Horizontal page overflow');
        for (const selector of ['#start', '#park', '#list', '[data-fav="-1"]', '[data-fav="1"]']) {
            await reachable(find(selector));
        }

        const frequency = () => find('#mhz').innerText();
        const status = () => find('#status').innerText();
        const stationStatus = () => Promise.all([frequency(), find('#start').innerText(), status(), find('#name').innerText()]);
        const initialStatus = await stationStatus();
        const initialPicker = await find('#list').boundingBox();
        const strip = find('#mem');
        const bounds = await strip.boundingBox();
        const cdp = await context.newCDPSession(page);
        const touch = (type, fraction) => cdp.send('Input.dispatchTouchEvent', {
            type,
            touchPoints: fraction === undefined ? [] : [{
                x: bounds.x + bounds.width * fraction,
                y: bounds.y + bounds.height / 2,
            }],
        });
        for (const endEvent of ['touchEnd', 'touchCancel']) {
            await strip.press('Home');
            await touch('touchStart', 0.85);
            for (const fraction of [0.75, 0.65, 0.55, 0.45, 0.35, 0.25]) {
                await touch('touchMove', fraction);
            }
            await touch(endEvent);
            await page.waitForFunction(() => document.querySelector('#mem').scrollLeft > 0);
            assert.deepEqual(await find('#list').boundingBox(), initialPicker, 'Selection switcher moved');
            assert.deepEqual(await stationStatus(), initialStatus, 'Swipe initiated a transition or changed playback');
            // A prototype transition confirms after 650 ms.
            await page.waitForTimeout(700);
            assert.deepEqual(await stationStatus(), initialStatus, 'Swipe changed station after the transition delay');
        }

        await find('#mem [data-tune="903"]').tap();
        assert.match(await status(), /Ожидание · 90,3/, 'The tap did not start a pending transition');
        assert.equal(await frequency(), initialStatus[0], 'Tuning changed before confirmation');
        await page.waitForFunction(() => document.querySelector('#mhz').textContent === '90,3');

        await click('#park');
        await click('[data-do="cities"]');
        const query = find('#query');
        const city = await find('#cityStatus').innerText();
        const clear = find('#clearQuery');
        const cities = find('[data-city]');
        const allCities = await cities.count();
        assert(await clear.isHidden(), 'Clear button visible before typing');
        await query.fill('свет');
        assert(await cities.count() < allCities, 'Search did not filter cities');
        await reachable(clear);
        await clear.click();
        assert.equal(await query.inputValue(), '', 'Clear button did not clear the query');
        assert(await clear.isHidden(), 'Clear button stayed visible');
        assert(await query.evaluate(input => document.activeElement !== input), 'Clear button kept input focus');
        assert.equal(await cities.count(), allCities, 'City filter not cleared');
        assert.equal(await find('[data-city].chosen').count(), 1, 'Selected city not restored');
        assert.equal(await find('#cityStatus').innerText(), city, 'Selected city changed');

        await click('[data-do="back"]');
        await click('#nav [data-do="collections"]');
        await click('[data-do="newStation"]');
        assert.equal(await find('#freq').getAttribute('inputmode'), 'decimal', 'Frequency input must request a decimal keyboard');
        assert.equal(await find('#freq').getAttribute('readonly'), null, 'Frequency input is read only');
        for (const selector of ['#freq', '#dialog [data-do="submit"]', '#exit']) {
            await reachable(find(selector));
        }
        await click('#exit');
        await click('[data-do="efir"]');
        assert.equal(await frequency(), '90,3', 'Parking changed the confirmed frequency');
        assert.deepEqual(problems, []);
        const { width, height } = page.viewportSize();
        console.log(`PASS A ${theme} ${width}x${height}`);
    } finally {
        await page.close();
    }
}

async function main() {
    const [, , file, expectedDigest] = process.argv;
    const { PLAYWRIGHT_MODULE, CHROMIUM_EXECUTABLE } = process.env;
    assert(file && PLAYWRIGHT_MODULE && CHROMIUM_EXECUTABLE,
        'Pass an HTML file and set PLAYWRIGHT_MODULE and CHROMIUM_EXECUTABLE to installed tools');
    const input = readFileSync(file);
    if (expectedDigest) {
        assert.equal(createHash('sha256').update(input).digest('hex'), expectedDigest,
            'Prototype bytes changed after selection');
    }
    const html = input.toString('utf8');
    assert.match(html, /data-v="A"/, 'The pilot scenarios require the A prototype');
    const resources = [...html.matchAll(/\bdata:[^,\s"'<>)]*,/g)].map(match => match[0]);
    assert.deepEqual(resources, ['data:font/ttf;base64,'], 'Review new or missing embedded resources');
    assert.match(html, /Golos Text · SIL OFL<\/summary><pre>Copyright 2019 The Golos Text Project Authors/);
    assert.match(html, /SIL OPEN FONT LICENSE Version 1\.1/);
    assert.match(html, /THE FONT SOFTWARE IS PROVIDED "AS IS"|THE FONT SOFTWARE IS PROVIDED &quot;AS IS&quot;/);
    const { chromium } = require(PLAYWRIGHT_MODULE);
    const directory = mkdtempSync(join(tmpdir(), 'heterodyne-prototype-'));
    try {
        const snapshot = join(directory, 'prototype.html');
        writeFileSync(snapshot, input, { mode: 0o400, flag: 'wx' });
        const url = pathToFileURL(snapshot).href;
        const browser = await chromium.launch({ executablePath: CHROMIUM_EXECUTABLE, chromiumSandbox: true });
        try {
            for (const [width, height] of [[1024, 600], [1280, 720], [1920, 1080]]) {
                const context = await browser.newContext({
                    viewport: { width, height }, offline: true, serviceWorkers: 'block', hasTouch: true,
                });
                try {
                    for (const theme of ['night', 'day']) await checkPage(context, url, theme);
                } finally {
                    await context.close();
                }
            }
        } finally {
            await browser.close();
        }
    } finally {
        rmSync(directory, { recursive: true, force: true });
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
