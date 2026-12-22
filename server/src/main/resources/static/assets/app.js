'use strict';

// The pages work without this file. It adds local times, copy buttons, live progress and the tooltip of the chart.

const clock = new Intl.DateTimeFormat('en-GB', {hour: '2-digit', minute: '2-digit', second: '2-digit'});
const day = new Intl.DateTimeFormat('en-GB', {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
const date = new Intl.DateTimeFormat('en-GB', {day: 'numeric', month: 'short'});
const hour = new Intl.DateTimeFormat('en-GB', {hour: '2-digit', minute: '2-digit'});
const exact = new Intl.DateTimeFormat('en-GB', {dateStyle: 'full', timeStyle: 'long'});

function showLocalTimes(root) {
    const today = new Date().toDateString();
    for (const element of root.querySelectorAll('time[datetime]')) {
        const time = new Date(element.dateTime);
        element.textContent = time.toDateString() === today ? clock.format(time) : day.format(time);
        element.title = exact.format(time);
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

/** Loads the page again and replaces one part of it until the server stops marking that part as live. */
function follow(element, delay) {
    setTimeout(async () => {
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
                }
            }
        } catch {
            // no connection: try again later
        }
        if (next.dataset.live) {
            follow(next, Math.min(delay * 1.3, 15000));
        }
    }, delay);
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
document.querySelectorAll('[data-live]').forEach(element => follow(element, 1000));
document.querySelectorAll('.plot').forEach(chart);
