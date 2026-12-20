# TypeScript / JavaScript Language Module (`:languages:tsjs`)

Target IDE / Plugin: **WebStorm (`WS`) / IntelliJ IDEA Ultimate (`IU`)** — `JavaScript`.

## Planned Understanding-First Features
- Classify named arrow functions assigned to `const`/`let` as `FUNCTION` (not `CLOSURE`) and attach JSDoc from above the declaration.
- React/JSX/TSX support: fold `useEffect`/`useMemo`/`useCallback` with dependency-array badges, use `{/* @step: ... */}` / `{/* @end */}` (`CommentSyntax.JSX_STYLE`) inside JSX, and fold conditional JSX blocks as `CONTROL_FLOW` cards.
- Fold `.then().catch().finally()` chains and `Promise.all([...])` blocks as `ASYNC` / `TRANSFORM` cards; gutter markers for `await`, `throw`, and `Promise.reject`.
- Fold large multi-line object literals/configs/schemas (Redux slices, Zod schemas, route tables).
- Fold complex `type`, `interface`, conditional, and mapped types as `TYPE` cards with JSDoc summaries.

## Activating Locally
Add `tsjs` to `includeLanguages` in `gradle.properties` (or pass `-PincludeLanguages=rust,tsjs`).
