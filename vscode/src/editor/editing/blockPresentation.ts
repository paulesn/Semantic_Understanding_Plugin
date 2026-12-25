import { KIND_LABELS, lineCountOf, type SemanticBlock, type SemanticBlockKind } from '../../core/blocks/models.ts';
import { type PaletteGroup, paletteGroupOf } from '../../core/ui/palette.ts';
import { type OutlineNode, walkOutline } from './outline.ts';

/** VS Code product icon and theme color standing for a kind of block. */
export interface KindIcon {
    readonly icon: string;
    readonly color: string;
}

const ICONS: Readonly<Record<SemanticBlockKind, string>> = {
    STEP: 'tasklist',
    VALIDATION: 'verified',
    IO: 'arrow-swap',
    ERROR: 'shield',
    TRANSFORM: 'filter',
    REGION: 'bookmark',
    FUNCTION: 'symbol-method',
    IMPL: 'symbol-structure',
    TYPE: 'symbol-class',
    CONTROL_FLOW: 'git-branch',
    LOOP: 'sync',
    CLOSURE: 'json',
    ASYNC: 'watch',
    RESOURCE: 'plug',
    PREPROCESSOR: 'symbol-numeric',
    DSL: 'settings',
};

/** Theme colors closest to the accents of the cards. */
const COLORS: Readonly<Record<PaletteGroup, string>> = {
    functionAndStep: 'charts.blue',
    typeAndImpl: 'terminal.ansiCyan',
    flowAndValidation: 'charts.orange',
    loopIoAndResource: 'charts.green',
    error: 'charts.red',
    closureAsyncAndTransform: 'charts.purple',
    region: 'descriptionForeground',
};

/** Kinds that say little about a file without showing what is in them. */
const CONTAINERS: ReadonlySet<SemanticBlockKind> = new Set(['TYPE', 'IMPL', 'REGION', 'PREPROCESSOR']);

export function iconFor(kind: SemanticBlockKind): KindIcon {
    return { icon: ICONS[kind], color: COLORS[paletteGroupOf(kind)] };
}

/** Whether `block` has a description, be it its own or one inherited from another file. */
export function isDescribed(block: SemanticBlock): boolean {
    return block.hasExplicitDescription || block.externalDescriptionSource !== undefined;
}

/** What the block does or, as long as nobody has described it, what it is. */
export function labelFor(block: SemanticBlock): string {
    // Several impl blocks can belong to the same type, so its name does not tell them apart
    const isNamed = block.header !== undefined && block.symbolName !== undefined && block.kind !== 'IMPL';
    return isDescribed(block) || !isNamed ? block.summary : (block.symbolName ?? block.summary);
}

/** Kind and size of the block. */
export function detailFor(block: SemanticBlock): string {
    const lines = lineCountOf(block);
    return `${KIND_LABELS[block.kind]} · ${lines} ${lines === 1 ? 'line' : 'lines'}`;
}

/** Value that the menus of the view in package.json are matched against. */
export function contextValueFor(block: SemanticBlock): string {
    if (!block.hasExplicitDescription) {
        return 'block.undocumented';
    }
    return block.freshness === 'STALE' ? 'block.stale' : 'block.described';
}

/** Whether `node` is expanded at first: if it is a container, or if there are descriptions to be discovered in it. */
export function isInitiallyExpanded(node: OutlineNode): boolean {
    return CONTAINERS.has(node.block.kind) || [...walkOutline(node.children)].some(({ block }) => isDescribed(block));
}
