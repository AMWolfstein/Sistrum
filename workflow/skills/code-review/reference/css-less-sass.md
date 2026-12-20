# CSS / Less / Sass Review Guide

CSS and preprocessor code review guide covering performance, maintainability, responsive design, and browser compatibility.

## CSS variables vs hardcoding

### When to use variables

```css
/* ❌ Hardcoded: difficult to maintain */
.button {
  background: #3b82f6;
  border-radius: 8px;
}
.card {
  border: 1px solid #3b82f6;
  border-radius: 8px;
}

/* ✅ Use CSS variables */
:root {
  --color-primary: #3b82f6;
  --radius-md: 8px;
}
.button {
  background: var(--color-primary);
  border-radius: var(--radius-md);
}
.card {
  border: 1px solid var(--color-primary);
  border-radius: var(--radius-md);
}
```

### Variable naming convention

```css
/* Recommended variable categories */
:root {
  /* Colors */
  --color-primary: #3b82f6;
  --color-primary-hover: #2563eb;
  --color-text: #1f2937;
  --color-text-muted: #6b7280;
  --color-bg: #ffffff;
  --color-border: #e5e7eb;

  /* Spacing */
  --spacing-xs: 4px;
  --spacing-sm: 8px;
  --spacing-md: 16px;
  --spacing-lg: 24px;
  --spacing-xl: 32px;

  /* Typography */
  --font-size-sm: 14px;
  --font-size-base: 16px;
  --font-size-lg: 18px;
  --font-weight-normal: 400;
  --font-weight-bold: 700;

  /* Border radius */
  --radius-sm: 4px;
  --radius-md: 8px;
  --radius-lg: 12px;
  --radius-full: 9999px;

  /* Shadows */
  --shadow-sm: 0 1px 2px rgba(0, 0, 0, 0.05);
  --shadow-md: 0 4px 6px rgba(0, 0, 0, 0.1);

  /* Transitions */
  --transition-fast: 150ms ease;
  --transition-normal: 300ms ease;
}
```

### Variable scope recommendations

```css
/* ✅ Component-level variables: reduce global pollution */
.card {
  --card-padding: var(--spacing-md);
  --card-radius: var(--radius-md);

  padding: var(--card-padding);
  border-radius: var(--card-radius);
}

/* ⚠️ Avoid frequent dynamic variable changes via JS: affects performance */
```

### Review checklist

- [ ] Are color values using variables?
- [ ] Does spacing come from the design system?
- [ ] Are repeated values extracted into variables?
- [ ] Are variable names semantic?

---

## !important usage rules

### When it is acceptable

```css
/* ✅ Utility classes: explicitly need override */
.hidden { display: none !important; }
.sr-only { position: absolute !important; }

/* ✅ Override third-party library styles when source cannot be modified */
.third-party-modal {
  z-index: 9999 !important;
}

/* ✅ Print styles */
@media print {
  .no-print { display: none !important; }
}
```

### When it is prohibited

```css
/* ❌ Solve specificity problems: refactor selectors instead */
.button {
  background: blue !important;  /* Why is !important needed? */
}

/* ❌ Override your own styles */
.card { padding: 20px; }
.card { padding: 30px !important; }  /* Modify original rule directly */

/* ❌ In component styles */
.my-component .title {
  font-size: 24px !important;  /* Breaks component encapsulation */
}
```

### Alternatives

```css
/* Problem: need to override .btn styles */

/* ❌ Use !important */
.my-btn {
  background: red !important;
}

/* ✅ Increase specificity */
button.my-btn {
  background: red;
}

/* ✅ Use a more specific selector */
.container .my-btn {
  background: red;
}

/* ✅ Use :where() to lower specificity of overridden style */
:where(.btn) {
  background: blue;  /* Specificity is 0 */
}
.my-btn {
  background: red;   /* Can override normally */
}
```

### Review questions

```markdown
🔴 [blocking] "Found 15 uses of !important; explain why each is necessary"
🟡 [important] "This !important can be resolved by adjusting selector specificity"
💡 [suggestion] "Consider CSS Layers (@layer) to manage style priority"
```

---

## Performance considerations

### 🔴 High-risk performance issues

#### 1. `transition: all` problem

```css
/* ❌ Performance killer: browser checks all animatable properties */
.button {
  transition: all 0.3s ease;
}

/* ✅ Specify properties explicitly */
.button {
  transition: background-color 0.3s ease, transform 0.3s ease;
}

/* ✅ Use variables for multiple properties */
.button {
  --transition-duration: 0.3s;
  transition:
    background-color var(--transition-duration) ease,
    box-shadow var(--transition-duration) ease,
    transform var(--transition-duration) ease;
}
```

#### 2. box-shadow animation

```css
/* ❌ Triggers repaint every frame: seriously affects performance */
.card {
  box-shadow: 0 2px 4px rgba(0,0,0,0.1);
  transition: box-shadow 0.3s ease;
}
.card:hover {
  box-shadow: 0 8px 16px rgba(0,0,0,0.2);
}

/* ✅ Use pseudo-element + opacity */
.card {
  position: relative;
}
.card::after {
  content: '';
  position: absolute;
  inset: 0;
  box-shadow: 0 8px 16px rgba(0,0,0,0.2);
  opacity: 0;
  transition: opacity 0.3s ease;
  pointer-events: none;
  border-radius: inherit;
}
.card:hover::after {
  opacity: 1;
}
```

#### 3. Properties that trigger layout (Reflow)

```css
/* ❌ Animating these properties triggers layout recalculation */
.bad-animation {
  transition: width 0.3s, height 0.3s, top 0.3s, left 0.3s, margin 0.3s;
}

/* ✅ Animate only transform and opacity (compositing only) */
.good-animation {
  transition: transform 0.3s, opacity 0.3s;
}

/* Use translate instead of top/left for movement */
.move {
  transform: translateX(100px);  /* ✅ */
  /* left: 100px; */             /* ❌ */
}

/* Use scale instead of width/height for resizing */
.grow {
  transform: scale(1.1);  /* ✅ */
  /* width: 110%; */      /* ❌ */
}
```

### 🟡 Medium performance issues

#### Complex selectors

```css
/* ❌ Excessive nesting: slow selector matching */
.page .container .content .article .section .paragraph span {
  color: red;
}

/* ✅ Flatten */
.article-text {
  color: red;
}

/* ❌ Universal selectors */
* { box-sizing: border-box; }           /* Affects all elements */
[class*="icon-"] { display: inline; }   /* Attribute selector is slower */

/* ✅ Limit scope */
.icon-box * { box-sizing: border-box; }
```

#### Numerous shadows and filters

```css
/* ⚠️ Complex shadows affect rendering performance */
.heavy-shadow {
  box-shadow:
    0 1px 2px rgba(0,0,0,0.1),
    0 2px 4px rgba(0,0,0,0.1),
    0 4px 8px rgba(0,0,0,0.1),
    0 8px 16px rgba(0,0,0,0.1),
    0 16px 32px rgba(0,0,0,0.1);  /* 5 shadow layers */
}

/* ⚠️ Filters consume GPU resources */
.blur-heavy {
  filter: blur(20px) brightness(1.2) contrast(1.1);
  backdrop-filter: blur(10px);  /* More expensive */
}
```

### Performance optimization suggestions

```css
/* Use will-change to hint the browser (use cautiously) */
.animated-element {
  will-change: transform, opacity;
}

/* Remove will-change after animation completes */
.animated-element.idle {
  will-change: auto;
}

/* Use contain to limit repaint scope */
.card {
  contain: layout paint;  /* Tell browser internal changes do not affect outside */
}
```

### Review checklist

- [ ] Is `transition: all` used?
- [ ] Are width/height/top/left animated?
- [ ] Is box-shadow animated?
- [ ] Are selectors nested more than 3 levels?
- [ ] Is there unnecessary `will-change`?

---

## Responsive design checkpoints

### Mobile First principle

```css
/* ✅ Mobile First: base styles target mobile */
.container {
  padding: 16px;
  display: flex;
  flex-direction: column;
}

/* Progressive enhancement */
@media (min-width: 768px) {
  .container {
    padding: 24px;
    flex-direction: row;
  }
}

@media (min-width: 1024px) {
  .container {
    padding: 32px;
    max-width: 1200px;
    margin: 0 auto;
  }
}

/* ❌ Desktop First: requires overriding more styles */
.container {
  max-width: 1200px;
  padding: 32px;
  flex-direction: row;
}

@media (max-width: 1023px) {
  .container {
    padding: 24px;
  }
}

@media (max-width: 767px) {
  .container {
    padding: 16px;
    flex-direction: column;
    max-width: none;
  }
}
```

### Breakpoint recommendations

```css
/* Recommended breakpoints (based on content rather than devices) */
:root {
  --breakpoint-sm: 640px;   /* Large phone */
  --breakpoint-md: 768px;   /* Tablet portrait */
  --breakpoint-lg: 1024px;  /* Tablet landscape / small laptop */
  --breakpoint-xl: 1280px;  /* Desktop */
  --breakpoint-2xl: 1536px; /* Large desktop */
}

/* Usage example */
@media (min-width: 768px) { /* md */ }
@media (min-width: 1024px) { /* lg */ }
```

### Responsive review checklist

- [ ] Is Mobile First adopted?
- [ ] Are breakpoints based on content breakpoints rather than devices?
- [ ] Is breakpoint overlap avoided?
- [ ] Does text use relative units (rem/em)?
- [ ] Are touch targets large enough (≥44px)?
- [ ] Has portrait/landscape switching been tested?

### Common problems

```css
/* ❌ Fixed width */
.container {
  width: 1200px;
}

/* ✅ Maximum width + flexibility */
.container {
  width: 100%;
  max-width: 1200px;
  padding-inline: 16px;
}

/* ❌ Fixed-height text container */
.text-box {
  height: 100px;  /* Text may overflow */
}

/* ✅ Minimum height */
.text-box {
  min-height: 100px;
}

/* ❌ Small touch target */
.small-button {
  padding: 4px 8px;  /* Too small, difficult to tap */
}

/* ✅ Sufficient touch area */
.touch-button {
  min-height: 44px;
  min-width: 44px;
  padding: 12px 16px;
}
```

---

## Browser compatibility

### Features to check

| Feature | Compatibility | Recommendation |
|------|--------|------|
| CSS Grid | Modern browsers ✅ | IE needs Autoprefixer + testing |
| Flexbox | Widely supported ✅ | Older versions need prefixes |
| CSS Variables | Modern browsers ✅ | IE unsupported; fallback needed |
| `gap` (flexbox) | Relatively new ⚠️ | Safari 14.1+ |
| `:has()` | Relatively new ⚠️ | Firefox 121+ |
| `container queries` | Relatively new ⚠️ | Browsers after 2023 |
| `@layer` | Relatively new ⚠️ | Check target browsers |

### Fallback strategies

```css
/* CSS variable fallback */
.button {
  background: #3b82f6;              /* Fallback value */
  background: var(--color-primary); /* Modern browsers */
}

/* Flexbox gap fallback */
.flex-container {
  display: flex;
  gap: 16px;
}
/* Legacy browser fallback */
.flex-container > * + * {
  margin-left: 16px;
}

/* Grid fallback */
.grid {
  display: flex;
  flex-wrap: wrap;
}
@supports (display: grid) {
  .grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  }
}
```

### Autoprefixer configuration

```javascript
// postcss.config.js
module.exports = {
  plugins: [
    require('autoprefixer')({
      // Configure according to browserslist
      grid: 'autoplace',  // Enable Grid prefixes (IE support)
      flexbox: 'no-2009', // Only modern flexbox syntax
    }),
  ],
};

// package.json
{
  "browserslist": [
    "> 1%",
    "last 2 versions",
    "not dead",
    "not ie 11"  // According to project requirements
  ]
}
```

### Review checklist

- [ ] Has [Can I Use](https://caniuse.com) been checked?
- [ ] Do new features have fallbacks?
- [ ] Is Autoprefixer configured?
- [ ] Does browserslist meet project requirements?
- [ ] Tested in target browsers?

---

## Less / Sass specific issues

### Nesting depth

```scss
/* ❌ Excessive nesting: compiled selector too long */
.page {
  .container {
    .content {
      .article {
        .title {
          color: red;  // Compiles to .page .container .content .article .title
        }
      }
    }
  }
}

/* ✅ At most 3 levels */
.article {
  &__title {
    color: red;
  }

  &__content {
    p { margin-bottom: 1em; }
  }
}
```

### Mixin vs Extend vs variables

```scss
@use 'sass:color';

/* Variable: for a single value */
$primary-color: #3b82f6;

/* Mixin: for configurable code blocks */
@mixin button-variant($bg, $text) {
  background: $bg;
  color: $text;
  &:hover {
    // Dart Sass deprecated global darken()/lighten(); use color module
    background: color.adjust($bg, $lightness: -10%);
    // color.scale($bg, $lightness: -10%) adjusts proportionally for more natural lightness transitions
  }
}

/* Extend: share identical styles (use cautiously) */
%visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip-path: inset(50%);  /* clip: rect() is deprecated; use clip-path */
  white-space: nowrap;    /* Prevent content from wrapping into one column and expanding layout */
}

.sr-only {
  @extend %visually-hidden;
}

/* ⚠️ Problems with @extend */
// May generate unexpected selector combinations
// Cannot use in @media
// Prefer mixin
```

### Review checklist

- [ ] Is nesting more than 3 levels?
- [ ] Is @extend overused?
- [ ] Are mixins overly complex?
- [ ] Is compiled CSS size reasonable?

---

## Quick review checklist

### 🔴 Must fix

```markdown
□ transition: all
□ Animate width/height/top/left/margin
□ Numerous !important declarations
□ Hardcoded colors/spacing repeated >3 times
□ Selector nesting >4 levels
```

### 🟡 Recommended fixes

```markdown
□ Missing responsive handling
□ Desktop First used
□ Complex box-shadow animated
□ Missing browser compatibility fallback
□ CSS variable scope too broad
```

### 🟢 Optimization suggestions

```markdown
□ CSS Grid could simplify layout
□ CSS variables could extract repeated values
□ @layer could manage priority
□ contain could optimize performance
```

---

## Recommended tools

| Tool | Purpose |
|------|------|
| [Stylelint](https://stylelint.io/) | CSS code checks |
| [PurgeCSS](https://purgecss.com/) | Remove unused CSS |
| [Autoprefixer](https://autoprefixer.github.io/) | Automatically add prefixes |
| [CSS Stats](https://cssstats.com/) | Analyze CSS statistics |
| [Can I Use](https://caniuse.com/) | Browser compatibility lookup |

---

## References

- [CSS Performance Optimization - MDN](https://developer.mozilla.org/en-US/docs/Learn_web_development/Extensions/Performance/CSS)
- [What a CSS Code Review Might Look Like - CSS-Tricks](https://css-tricks.com/what-a-css-code-review-might-look-like/)
- [How to Animate Box-Shadow - Tobias Ahlin](https://tobiasahlin.com/blog/how-to-animate-box-shadow/)
- [Media Query Fundamentals - MDN](https://developer.mozilla.org/en-US/docs/Learn_web_development/Core/CSS_layout/Media_queries)
- [Autoprefixer - GitHub](https://github.com/postcss/autoprefixer)
