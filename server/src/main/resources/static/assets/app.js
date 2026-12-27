'use strict';

// The pages work without this file. It adds local times, copy buttons, live progress, the tooltip of the chart and
// a preview of templates and conditions while somebody is typing.

const clock = new Intl.DateTimeFormat('en-GB', {hour: '2-digit', minute: '2-digit', second: '2-digit'});
const day = new Intl.DateTimeFormat('en-GB', {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
const date = new Intl.DateTimeFormat('en-GB', {day: 'numeric', month: 'short'});
const hour = new Intl.DateTimeFormat('en-GB', {hour: '2-digit', minute: '2-digit'});
const exact = new Intl.DateTimeFormat('en-GB', {dateStyle: 'full', timeStyle: 'long'});

function showLocalTimes(root) {
    const today = new Date().toDateString();
    const short = time => time.toDateString() === today ? clock.format(time) : day.format(time);
    for (const element of root.querySelectorAll('time[datetime]')) {
        const time = new Date(element.dateTime);
        element.textContent = short(time);
        element.title = exact.format(time);
    }
    // an option cannot contain anything but text
    for (const option of root.querySelectorAll('option[data-created]')) {
        option.textContent = `${option.dataset.event}, ${short(new Date(option.dataset.created))}`;
    }
}

function copyOnClick(event) {
    const button = event.target.closest('[data-copy]');
    if (!button) {
        return;
    }
    const source = document.getElementById(button.dataset.copy);
    navigator.clipboard.writeText(source.textContent).then(() => {
        button.textContent = 'Copied';
    }, () => {
        // not allowed, for example without https: select the text, so that Ctrl+C works
        getSelection().selectAllChildren(source);
    });
}

/**
 * Loads the page again and replaces one part of it until the server stops marking that part as live. The mark can say
 * after how many milliseconds there will be something new.
 */
function follow(element, delay) {
    setTimeout(async () => {
        if (!element.isConnected) {
            return;
        }
        let next = element;
        try {
            if (!document.hidden) {
                const response = await fetch(location.href, {headers: {Accept: 'text/html'}});
                if (response.redirected) {
                    location.reload();
                    return;
                }
                const page = new DOMParser().parseFromString(await response.text(), 'text/html');
                const fresh = page.getElementById(element.id);
                // a focused button must not disappear under the finger
                if (response.ok && fresh && !element.contains(document.activeElement)) {
                    next = document.importNode(fresh, true);
                    showLocalTimes(next);
                    element.replaceWith(next);
                    enliven(next);
                }
            }
        } catch {
            // no connection: try again later
        }
        if (next.dataset.live) {
            follow(next, Number(next.dataset.live) || Math.min(delay * 1.3, 15000));
        }
    }, delay);
}

/** Counts from what the server said was left, because the clock of the reader may be wrong. */
function countDown(element) {
    const end = performance.now() + Number(element.dataset.left);
    const tick = () => {
        const seconds = Math.max(0, Math.ceil((end - performance.now()) / 1000));
        element.textContent = seconds > 90 ? `in ${Math.round(seconds / 60)} minutes` : seconds ? `in ${seconds} s` : 'now';
        if (seconds && element.isConnected) {
            setTimeout(tick, 250);
        }
    };
    tick();
}

/** For parts that have just been put into the page. */
function enliven(part) {
    part.querySelectorAll('[data-left]').forEach(countDown);
    const said = document.getElementById('said');
    const news = part.closest('[data-in-place]')?.querySelector('[data-said]')?.dataset.said;
    if (said && news && said.textContent !== news) {
        said.textContent = news;
    }
}

/** Sends the forms of one part of the page without loading everything else again. */
async function sendInPlace(event) {
    const form = event.target;
    const part = form.closest('[data-in-place]');
    if (!part) {
        return;
    }
    event.preventDefault();
    if (part.dataset.busy) {
        return;
    }
    part.dataset.busy = 'true';
    const pressed = event.submitter?.id;
    try {
        const response = await fetch(form.action, {method: 'POST', body: new URLSearchParams(new FormData(form))});
        const page = new DOMParser().parseFromString(await response.text(), 'text/html');
        const next = document.importNode(page.getElementById(part.id), true);
        part.replaceWith(next);
        enliven(next);
        (document.getElementById(pressed) ?? next.querySelector('.button')).focus({preventScroll: true});
        next.querySelectorAll('[data-live]').forEach(element => follow(element, Number(element.dataset.live)));
    } catch {
        // the usual way shows what is wrong
        form.submit();
    }
}

/** Adds and removes lines of a form without loading the page again. */
function rows(list) {
    const form = list.closest('form');

    function empty(row) {
        row.querySelectorAll('input').forEach(input => { input.value = ''; });
        row.querySelector('select').selectedIndex = 0;
        return row;
    }

    form.addEventListener('click', event => {
        const button = event.target.closest('[name=add], [name=remove]');
        if (!button) {
            return;
        }
        event.preventDefault();
        let row = button.closest('.condition');
        if (!row) {
            row = empty(list.lastElementChild.cloneNode(true));
            list.append(row);
        } else if (list.childElementCount === 1) {
            empty(row);
        } else {
            const next = row.nextElementSibling ?? row.previousElementSibling;
            row.remove();
            row = next;
        }
        row.querySelector('input').focus();
        form.dispatchEvent(new Event('input'));
    });
}

/** Tries a template or conditions again after every change of the form. */
function preview(form) {
    const text = form.elements.template;
    let timer;
    let latest = 0;

    async function show(start) {
        const call = ++latest;
        const fields = new URLSearchParams(new FormData(form));
        if (start) {
            fields.set('start', start);
        }
        try {
            const response = await fetch(form.dataset.preview, {method: 'POST', body: fields});
            const page = new DOMParser().parseFromString(await response.text(), 'text/html');
            if (!response.ok || response.redirected || call !== latest) {
                return;
            }
            for (const part of form.querySelectorAll('[data-fresh]')) {
                const fresh = document.importNode(page.getElementById(part.id), true);
                showLocalTimes(fresh);
                // what has not changed keeps its scroll position
                if (fresh.innerHTML !== part.innerHTML) {
                    part.replaceChildren(...fresh.childNodes);
                }
            }
            if (start) {
                const suggested = page.querySelector('textarea[name=template]').value;
                text.select();
                // unlike a new value this can be undone with Ctrl+Z, so nobody loses a template
                if (!document.execCommand('insertText', false, suggested)) {
                    text.value = suggested;
                }
            }
        } catch {
            // no connection: the next change tries again
        }
    }

    form.addEventListener('input', () => {
        clearTimeout(timer);
        timer = setTimeout(show, 350);
    });
    form.addEventListener('submit', event => {
        if (event.submitter?.name === 'start') {
            event.preventDefault();
            show(event.submitter.value);
        }
    });
    form.querySelector('[data-by-hand]').hidden = true;
}

function chart(plot) {
    const svg = plot.querySelector('.columns');
    const tooltip = plot.querySelector('.tooltip');
    const columns = [...plot.querySelectorAll('.column')];
    const week = svg.dataset.range === 'WEEK';
    let active = -1;

    for (const label of plot.querySelectorAll('[data-label]')) {
        label.textContent = (week ? date : hour).format(new Date(label.dataset.label));
    }

    function line(label, value) {
        const row = document.createElement('p');
        const name = document.createElement('span');
        name.textContent = label;
        row.append(name);
        if (value !== undefined) {
            const number = document.createElement('b');
            number.textContent = Number(value).toLocaleString('en');
            row.append(number);
        }
        return row;
    }

    function show(index) {
        if (index === active) {
            return;
        }
        columns[active]?.classList.remove('active');
        active = index;
        const column = columns[index];
        tooltip.hidden = !column;
        if (!column) {
            return;
        }
        column.classList.add('active');
        const start = new Date(column.dataset.start);
        tooltip.replaceChildren(
            line(`${(week ? day : hour).format(start)} – ${hour.format(new Date(column.dataset.end))}`),
            line('Delivered', column.dataset.delivered), line('Not delivered yet', column.dataset.open),
            line('Failed', column.dataset.failed));
        const slot = column.querySelector('.hit').getBoundingClientRect();
        const area = plot.getBoundingClientRect();
        const right = slot.right - area.left + 8;
        const fits = right + tooltip.offsetWidth <= area.width;
        // set through the style object, which the content security policy allows
        tooltip.style.left = `${fits ? right : slot.left - area.left - tooltip.offsetWidth - 8}px`;
    }

    svg.addEventListener('pointermove', event => {
        const box = svg.getBoundingClientRect();
        show(Math.max(0, Math.min(columns.length - 1, Math.floor((event.clientX - box.left) / box.width * columns.length))));
    });
    svg.addEventListener('pointerleave', () => show(-1));
    svg.addEventListener('blur', () => show(-1));
    svg.addEventListener('keydown', event => {
        const step = {ArrowLeft: -1, ArrowRight: 1}[event.key];
        if (step) {
            event.preventDefault();
            show(active < 0 ? columns.length - 1 : Math.max(0, Math.min(columns.length - 1, active + step)));
        } else if (event.key === 'Escape') {
            show(-1);
        }
    });
}

showLocalTimes(document);
document.addEventListener('click', copyOnClick);
document.addEventListener('submit', sendInPlace);
document.querySelectorAll('[data-left]').forEach(countDown);
document.querySelectorAll('[data-live]').forEach(element => follow(element, Number(element.dataset.live) || 1000));
document.querySelectorAll('.plot').forEach(chart);
document.querySelectorAll('[data-rows]').forEach(rows);
document.querySelectorAll('[data-preview]').forEach(preview);
