/** Creates an element with these properties and children. */
export function element<Tag extends keyof HTMLElementTagNameMap>(
    tag: Tag,
    properties: Partial<HTMLElementTagNameMap[Tag]> = {},
    ...children: (Node | string)[]
): HTMLElementTagNameMap[Tag] {
    const result = Object.assign(document.createElement(tag), properties);
    result.append(...children);
    return result;
}
