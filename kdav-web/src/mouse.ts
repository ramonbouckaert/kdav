/*
 * What the mouse does with the list, which is the same as in a file manager: a click selects an entry, a double click
 * opens it, and dragging draws a box around what to select. A finger scrolls instead, and opens things at once. The
 * keyboard can select too.
 */

import { element } from './dom';
import {
    extendSelection, isParent, linkAt, linksBetween, select, selectAll, selectedLinks, selectNext, selectOnly,
    selectUpTo, toggle,
} from './selection';
import { statusBox } from './status';
import { nameOf } from './webdav';

/** How many pixels the mouse can move during a click. */
const TOLERANCE = 4;

/** So many pixels from the top of the window, and from the bottom or the status there, dragging scrolls. */
const EDGE = 20;

/** In pixels for every frame. */
const SPEED = 12;

interface Drag {
    /** Where it started on the page, which can have scrolled since then. */
    start: { x: number; y: number };
    /** Where the mouse is in the window. */
    end: { x: number; y: number };
    /** What stays selected, whether it is in the box or not. */
    others: HTMLAnchorElement[];
    /** Null until the mouse has moved far enough. */
    box: HTMLElement | null;
}

/** The header of the page. No box can be drawn over this, or over the status at the bottom. */
const header = document.querySelector('h1')!;

let drag: Drag | null = null;
/** Whether a box was drawn since the button was pressed. The browser takes that for a click too. */
let wasDrawn = false;
let isFinger = false;
/** Whether the Enter key was used last. Firefox says that its clicks are those of a mouse. */
let isEnter = false;

/** Whether something is not a part of the list or the space around it. */
const isApart = (target: EventTarget | null) =>
    (target as Element).closest?.('dialog, #menu, #status, #search') != null;

/** Whether a key is meant for the list. While there is a question, none is, even if nothing in that has the focus. */
export const isForList = ({ target }: KeyboardEvent) => !isApart(target) && document.querySelector('dialog[open]') === null;

const isAdding = ({ ctrlKey, metaKey }: MouseEvent | KeyboardEvent) => ctrlKey || metaKey;

function endDrag() {
    drag?.box?.remove();
    drag = null;
}

/** Draws the box in every frame, because its start moves when the page scrolls. */
function draw() {
    if (!drag?.box) return;
    const { start, end, others, box } = drag;
    const ceiling = header.getBoundingClientRect().bottom;
    const floor = statusBox.hidden ? Infinity : statusBox.getBoundingClientRect().top;
    if (end.y < EDGE) scrollBy(0, -SPEED);
    else if (end.y > Math.min(document.documentElement.clientHeight, floor) - EDGE) scrollBy(0, SPEED);
    const x = start.x - scrollX;
    const y = start.y - scrollY;
    const endY = Math.min(Math.max(end.y, ceiling), floor);
    const top = Math.min(y, endY);
    const bottom = Math.max(y, endY);
    Object.assign(box.style, {
        left: `${Math.min(x, end.x)}px`,
        top: `${top}px`,
        width: `${Math.abs(x - end.x)}px`,
        height: `${Math.min(bottom, floor) - top}px`, // the start can have scrolled behind the status
    });
    select([...others, ...linksBetween(top, bottom)]); // rows are as wide as the page
    requestAnimationFrame(draw);
}

export function followMouse() {
    addEventListener('pointerdown', (event) => {
        const { target, button, pointerType, clientX: x, clientY: y } = event;
        isFinger = pointerType === 'touch';
        isEnter = false;
        wasDrawn = false;
        endDrag();
        const { clientWidth, clientHeight } = document.documentElement;
        const isScrollbar = x >= clientWidth || y >= clientHeight;
        if (button !== 0 || isFinger || isScrollbar || isApart(target) || header.contains(target as Node)) return;
        const others = isAdding(event) || event.shiftKey ? selectedLinks() : [];
        drag = { start: { x: x + scrollX, y: y + scrollY }, end: { x, y }, others, box: null };
    });

    addEventListener('pointermove', ({ buttons, clientX: x, clientY: y }) => {
        if (drag === null) return;
        if ((buttons & 1) === 0) return endDrag(); // it was released where the page does not hear of it
        drag.end = { x, y };
        if (drag.box || Math.hypot(x + scrollX - drag.start.x, y + scrollY - drag.start.y) < TOLERANCE) return;
        drag.box = element('div', { id: 'box' });
        document.body.append(drag.box);
        wasDrawn = true;
        draw();
    });

    for (const type of ['pointerup', 'pointercancel', 'contextmenu']) addEventListener(type, endDrag);

    // The column can be too narrow for a name. The server does not send them twice only for this.
    addEventListener('pointerover', ({ target }) => {
        const link = (target as Element).closest?.<HTMLAnchorElement>('#list tbody a');
        if (link && !isParent(link)) link.title = nameOf(link);
    });

    addEventListener('dragstart', (event) => {
        if (!isApart(event.target)) event.preventDefault(); // or the browser would drag the link
    });

    addEventListener('click', (event) => {
        const target = event.target as Element;
        if (event.detail === 0 || isEnter || isApart(target)) return; // the first is from a script
        if (wasDrawn) return event.preventDefault();
        if (isFinger && target.closest('a')) {
            const link = linkAt(target);
            if (link) selectOnly(link); // so that people see what they have touched until it is open
            return;
        }
        if (target.closest('#list tbody')) event.preventDefault();
        const link = isFinger ? null : linkAt(target);
        if (link === null) {
            if (!isAdding(event) && !event.shiftKey) select([]);
        } else if (event.shiftKey) selectUpTo(link);
        else if (isAdding(event)) toggle(link);
        else selectOnly(link);
    });

    addEventListener('dblclick', (event) => {
        if (isFinger || isAdding(event) || event.shiftKey) return;
        linkAt(event.target as Element)?.click();
    });

    addEventListener('keydown', (event) => {
        if (event.key === 'Enter') isEnter = true;
        if (!isForList(event)) return;
        if (event.key === 'Escape') select([]);
        const isArrow = event.key === 'ArrowUp' || event.key === 'ArrowDown';
        if (isArrow && !isAdding(event) && !event.altKey) {
            event.preventDefault(); // or the page would scroll
            const direction = event.key === 'ArrowUp' ? 'above' : 'below';
            if (event.shiftKey) extendSelection(direction);
            else selectNext(direction);
        }
        if (!isAdding(event) || event.key.toLowerCase() !== 'a') return;
        event.preventDefault();
        selectAll();
    });
}
