# Vue 3 Code Review Guide

> Vue 3 Composition API code review guide covering core topics such as reactivity, Props/Emits, watchers, composables, and new Vue 3.5 features.

## Contents

- [Reactivity system](#reactivity-system)
- [Props & Emits](#props--emits)
- [Vue 3.5 new features](#vue-35-new-features)
- [Watchers](#watchers)
- [Template best practices](#template-best-practices)
- [Composables](#composables)
- [Performance optimization](#performance-optimization)
- [Review Checklist](#review-checklist)

---

## Reactivity system

### Choosing ref vs reactive

```vue
<!-- ✅ Use ref for primitive types -->
<script setup lang="ts">
const count = ref(0)
const name = ref('Vue')

// ref requires .value access
count.value++
</script>

<!-- ✅ Use reactive for objects/arrays (optional) -->
<script setup lang="ts">
const state = reactive({
  user: null,
  loading: false,
  error: null
})

// Access reactive directly
state.loading = true
</script>

<!-- 💡 Modern best practice: use ref throughout for consistency -->
<script setup lang="ts">
const user = ref<User | null>(null)
const loading = ref(false)
const error = ref<Error | null>(null)
</script>
```

### Destructuring reactive objects

```vue
<!-- ❌ Destructuring reactive loses reactivity -->
<script setup lang="ts">
const state = reactive({ count: 0, name: 'Vue' })
const { count, name } = state  // Loses reactivity!
</script>

<!-- ✅ Use toRefs to preserve reactivity -->
<script setup lang="ts">
const state = reactive({ count: 0, name: 'Vue' })
const { count, name } = toRefs(state)  // Preserves reactivity
// Or use ref directly
const count = ref(0)
const name = ref('Vue')
</script>
```

### Side effects in computed

```vue
<!-- ❌ Produce side effects in computed -->
<script setup lang="ts">
const fullName = computed(() => {
  console.log('Computing...')  // Side effect!
  otherRef.value = 'changed'   // Modifies other state!
  return `${firstName.value} ${lastName.value}`
})
</script>

<!-- ✅ computed is only for derived state -->
<script setup lang="ts">
const fullName = computed(() => {
  return `${firstName.value} ${lastName.value}`
})
// Put side effects in watch or event handlers
watch(fullName, (name) => {
  console.log('Name changed:', name)
})
</script>
```

### shallowRef optimization

```vue
<!-- ❌ Using ref on large objects causes deep conversion -->
<script setup lang="ts">
const largeData = ref(hugeNestedObject)  // Deep reactivity, high performance overhead
</script>

<!-- ✅ Use shallowRef to avoid deep conversion -->
<script setup lang="ts">
const largeData = shallowRef(hugeNestedObject)

// Only replacing the whole value triggers an update
function updateData(newData) {
  largeData.value = newData  // ✅ Triggers an update
}

// ❌ Modifying nested properties does not trigger updates
// largeData.value.nested.prop = 'new'

// Use triggerRef when manual triggering is needed
import { triggerRef } from 'vue'
largeData.value.nested.prop = 'new'
triggerRef(largeData)
</script>
```

---

## Props & Emits

### Directly modifying props

```vue
<!-- ❌ Modify props directly -->
<script setup lang="ts">
const props = defineProps<{ user: User }>()
props.user.name = 'New Name'  // Never modify props directly!
</script>

<!-- ✅ Use emit to notify the parent component to update -->
<script setup lang="ts">
const props = defineProps<{ user: User }>()
const emit = defineEmits<{
  update: [name: string]
}>()
const updateName = (name: string) => emit('update', name)
</script>
```

### defineProps type declarations

```vue
<!-- ❌ defineProps lacks type declarations -->
<script setup lang="ts">
const props = defineProps(['title', 'count'])  // No type checking
</script>

<!-- ✅ Use type declarations + withDefaults -->
<script setup lang="ts">
interface Props {
  title: string
  count?: number
  items?: string[]
}
const props = withDefaults(defineProps<Props>(), {
  count: 0,
  items: () => []  // Object/array defaults need factory functions
})
</script>
```

### defineEmits type safety

```vue
<!-- ❌ defineEmits lacks types -->
<script setup lang="ts">
const emit = defineEmits(['update', 'delete'])  // No type checking
emit('update', someValue)  // Parameter type is unsafe
</script>

<!-- ✅ Complete type definitions -->
<script setup lang="ts">
const emit = defineEmits<{
  update: [id: number, value: string]
  delete: [id: number]
  'custom-event': [payload: CustomPayload]
}>()

// Now has complete type checking
emit('update', 1, 'new value')  // ✅
emit('update', 'wrong')  // ❌ TypeScript error
</script>
```

---

## Vue 3.5 new features

### Reactive Props Destructure (3.5+)

```vue
<!-- Before Vue 3.5: destructuring loses reactivity -->
<script setup lang="ts">
const props = defineProps<{ count: number }>()
// Use props.count or toRefs
</script>

<!-- ✅ Vue 3.5+: destructuring preserves reactivity -->
<script setup lang="ts">
const { count, name = 'default' } = defineProps<{
  count: number
  name?: string
}>()

// count and name automatically remain reactive!
// Can be used directly in templates and watch
watch(() => count, (newCount) => {
  console.log('Count changed:', newCount)
})
</script>

<!-- ✅ Use with default values -->
<script setup lang="ts">
const {
  title,
  count = 0,
  items = () => []  // Function as default (object/array)
} = defineProps<{
  title: string
  count?: number
  items?: () => string[]
}>()
</script>
```

### defineModel (3.4+)

```vue
<!-- ❌ Traditional v-model implementation: verbose -->
<script setup lang="ts">
const props = defineProps<{ modelValue: string }>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

// Requires computed for two-way binding
const value = computed({
  get: () => props.modelValue,
  set: (val) => emit('update:modelValue', val)
})
</script>

<!-- ✅ defineModel: concise v-model implementation -->
<script setup lang="ts">
// Automatically handles props and emit
const model = defineModel<string>()

// Use directly
model.value = 'new value'  // Automatically emits
</script>
<template>
  <input v-model="model" />
</template>

<!-- ✅ Named v-model -->
<script setup lang="ts">
// Implementation of v-model:title
const title = defineModel<string>('title')

// With default values and options
const count = defineModel<number>('count', {
  default: 0,
  required: false
})
</script>

<!-- ✅ Multiple v-model bindings -->
<script setup lang="ts">
const firstName = defineModel<string>('firstName')
const lastName = defineModel<string>('lastName')
</script>
<template>
  <!-- Parent component usage: <MyInput v-model:first-name="first" v-model:last-name="last" /> -->
</template>

<!-- ✅ v-model modifiers -->
<script setup lang="ts">
const [model, modifiers] = defineModel<string>()

// Check modifiers
if (modifiers.capitalize) {
  // Handle the .capitalize modifier
}
</script>
```

### useTemplateRef (3.5+)

```vue
<!-- Traditional approach: ref attribute and variable have the same name -->
<script setup lang="ts">
const inputRef = ref<HTMLInputElement | null>(null)
</script>
<template>
  <input ref="inputRef" />
</template>

<!-- ✅ useTemplateRef: clearer template references -->
<script setup lang="ts">
import { useTemplateRef } from 'vue'

const input = useTemplateRef<HTMLInputElement>('my-input')

onMounted(() => {
  input.value?.focus()
})
</script>
<template>
  <input ref="my-input" />
</template>

<!-- ✅ Dynamic ref -->
<script setup lang="ts">
const refKey = ref('input-a')
const dynamicInput = useTemplateRef<HTMLInputElement>(refKey)
</script>
```

### useId (3.5+)

```vue
<!-- ❌ Manually generated IDs may collide -->
<script setup lang="ts">
const id = `input-${Math.random()}`  // SSR inconsistency!
</script>

<!-- ✅ useId: SSR-safe unique ID -->
<script setup lang="ts">
import { useId } from 'vue'

const id = useId()  // For example: 'v-0'
</script>
<template>
  <label :for="id">Name</label>
  <input :id="id" />
</template>

<!-- ✅ Use in form components -->
<script setup lang="ts">
const inputId = useId()
const errorId = useId()
</script>
<template>
  <label :for="inputId">Email</label>
  <input
    :id="inputId"
    :aria-describedby="errorId"
  />
  <span :id="errorId" class="error">{{ error }}</span>
</template>
```

### onWatcherCleanup (3.5+)

```vue
<!-- Traditional approach: third watch argument -->
<script setup lang="ts">
watch(source, async (value, oldValue, onCleanup) => {
  const controller = new AbortController()
  onCleanup(() => controller.abort())
  // ...
})
</script>

<!-- ✅ onWatcherCleanup: more flexible cleanup -->
<script setup lang="ts">
import { onWatcherCleanup } from 'vue'

watch(source, async (value) => {
  const controller = new AbortController()
  onWatcherCleanup(() => controller.abort())

  // Can be called at any position, not limited to the beginning of the callback
  if (someCondition) {
    const anotherResource = createResource()
    onWatcherCleanup(() => anotherResource.dispose())
  }

  await fetchData(value, controller.signal)
})
</script>
```

### Deferred Teleport (3.5+)

```vue
<!-- ❌ Teleport target must exist at mount time -->
<template>
  <Teleport to="#modal-container">
    <!-- Throws an error if #modal-container does not exist -->
  </Teleport>
</template>

<!-- ✅ defer attribute delays mounting -->
<template>
  <Teleport to="#modal-container" defer>
    <!-- Wait for the target element to exist before mounting -->
    <Modal />
  </Teleport>
</template>
```

---

## Watchers

### watch vs watchEffect

```vue
<script setup lang="ts">
// ✅ watch: explicitly specify dependencies, execute lazily
watch(
  () => props.userId,
  async (userId) => {
    user.value = await fetchUser(userId)
  }
)

// ✅ watchEffect: automatically collect dependencies, execute immediately
watchEffect(async () => {
  // Automatically tracks props.userId
  user.value = await fetchUser(props.userId)
})

// 💡 Selection guide:
// - Need the previous value? Use watch
// - Need lazy execution? Use watch
// - Complex dependencies? Use watchEffect
</script>
```

### watch cleanup function

```vue
<!-- ❌ watch lacks cleanup, which may leak memory -->
<script setup lang="ts">
watch(searchQuery, async (query) => {
  const controller = new AbortController()
  const data = await fetch(`/api/search?q=${query}`, {
    signal: controller.signal
  })
  results.value = await data.json()
  // If query changes rapidly, old requests are not canceled!
})
</script>

<!-- ✅ Use onCleanup to clean up side effects -->
<script setup lang="ts">
watch(searchQuery, async (query, _, onCleanup) => {
  const controller = new AbortController()
  onCleanup(() => controller.abort())  // Cancel old request

  try {
    const data = await fetch(`/api/search?q=${query}`, {
      signal: controller.signal
    })
    results.value = await data.json()
  } catch (e) {
    if (e.name !== 'AbortError') throw e
  }
})
</script>
```

### watch options

```vue
<script setup lang="ts">
// ✅ immediate: execute once immediately
watch(
  userId,
  async (id) => {
    user.value = await fetchUser(id)
  },
  { immediate: true }
)

// ✅ deep: deep watching (expensive, use cautiously)
watch(
  state,
  (newState) => {
    console.log('State changed deeply')
  },
  { deep: true }
)

// ✅ flush: 'post': execute after DOM updates
watch(
  source,
  () => {
    // Can safely access the updated DOM
    // nextTick is no longer needed
  },
  { flush: 'post' }
)

// ✅ once: true (Vue 3.4+): execute only once
watch(
  source,
  (value) => {
    console.log('Runs only once:', value)
  },
  { once: true }
)
</script>
```

### Watching multiple sources

```vue
<script setup lang="ts">
// ✅ Watch multiple refs
watch(
  [firstName, lastName],
  ([newFirst, newLast], [oldFirst, oldLast]) => {
    console.log(`Name changed from ${oldFirst} ${oldLast} to ${newFirst} ${newLast}`)
  }
)

// ✅ Watch a specific property of a reactive object
watch(
  () => [state.count, state.name],
  ([count, name]) => {
    console.log(`count: ${count}, name: ${name}`)
  }
)
</script>
```

---

## Template best practices

### v-for key

```vue
<!-- ❌ Use index as key in v-for -->
<template>
  <li v-for="(item, index) in items" :key="index">
    {{ item.name }}
  </li>
</template>

<!-- ✅ Use a unique identifier as key -->
<template>
  <li v-for="item in items" :key="item.id">
    {{ item.name }}
  </li>
</template>

<!-- ✅ Composite key (when no unique ID exists) -->
<template>
  <li v-for="(item, index) in items" :key="`${item.name}-${item.type}-${index}`">
    {{ item.name }}
  </li>
</template>
```

### v-if and v-for precedence

```vue
<!-- ❌ Use v-if and v-for together -->
<template>
  <li v-for="user in users" v-if="user.active" :key="user.id">
    {{ user.name }}
  </li>
</template>

<!-- ✅ Filter with computed -->
<script setup lang="ts">
const activeUsers = computed(() =>
  users.value.filter(user => user.active)
)
</script>
<template>
  <li v-for="user in activeUsers" :key="user.id">
    {{ user.name }}
  </li>
</template>

<!-- ✅ Or wrap with template -->
<template>
  <template v-for="user in users" :key="user.id">
    <li v-if="user.active">
      {{ user.name }}
    </li>
  </template>
</template>
```

### Event handling

```vue
<!-- ❌ Complex inline logic -->
<template>
  <button @click="items = items.filter(i => i.id !== item.id); count--">
    Delete
  </button>
</template>

<!-- ✅ Use methods -->
<script setup lang="ts">
const deleteItem = (id: number) => {
  items.value = items.value.filter(i => i.id !== id)
  count.value--
}
</script>
<template>
  <button @click="deleteItem(item.id)">Delete</button>
</template>

<!-- ✅ Event modifiers -->
<template>
  <!-- Prevent default behavior -->
  <form @submit.prevent="handleSubmit">...</form>

  <!-- Stop propagation -->
  <button @click.stop="handleClick">...</button>

  <!-- Execute only once -->
  <button @click.once="handleOnce">...</button>

  <!-- Keyboard modifiers -->
  <input @keyup.enter="submit" @keyup.esc="cancel" />
</template>
```

---

## Composables

### Composable design principles

```typescript
// ✅ Good composable design
export function useCounter(initialValue = 0) {
  const count = ref(initialValue)

  const increment = () => count.value++
  const decrement = () => count.value--
  const reset = () => count.value = initialValue

  // Return reactive references and methods
  return {
    count: readonly(count),  // Readonly prevents external changes
    increment,
    decrement,
    reset
  }
}

// ❌ Do not return .value
export function useBadCounter() {
  const count = ref(0)
  return {
    count: count.value  // ❌ Loses reactivity!
  }
}
```

### Passing props to composables

```vue
<!-- ❌ Passing props to composables loses reactivity -->
<script setup lang="ts">
const props = defineProps<{ userId: string }>()
const { user } = useUser(props.userId)  // Loses reactivity!
</script>

<!-- ✅ Use toRef or computed to preserve reactivity -->
<script setup lang="ts">
const props = defineProps<{ userId: string }>()
const userIdRef = toRef(props, 'userId')
const { user } = useUser(userIdRef)  // Preserves reactivity
// Or use computed
const { user } = useUser(computed(() => props.userId))

// ✅ Vue 3.5+: use destructuring directly
const { userId } = defineProps<{ userId: string }>()
const { user } = useUser(() => userId)  // Getter function
</script>
```

### Async composables

```typescript
// ✅ Async composable pattern
export function useFetch<T>(url: MaybeRefOrGetter<string>) {
  const data = ref<T | null>(null)
  const error = ref<Error | null>(null)
  const loading = ref(false)

  const execute = async () => {
    loading.value = true
    error.value = null

    try {
      const response = await fetch(toValue(url))
      if (!response.ok) {
        throw new Error(`HTTP ${response.status}`)
      }
      data.value = await response.json()
    } catch (e) {
      error.value = e as Error
    } finally {
      loading.value = false
    }
  }

  // Automatically refetch when the reactive URL changes
  watchEffect(() => {
    toValue(url)  // Track dependency
    execute()
  })

  return {
    data: readonly(data),
    error: readonly(error),
    loading: readonly(loading),
    refetch: execute
  }
}

// Usage
const { data, loading, error, refetch } = useFetch<User[]>('/api/users')
```

### Lifecycle and cleanup

```typescript
// ✅ Correct lifecycle handling in composables
export function useEventListener(
  target: MaybeRefOrGetter<EventTarget>,
  event: string,
  handler: EventListener
) {
  // Add after component mounts
  onMounted(() => {
    toValue(target).addEventListener(event, handler)
  })

  // Remove when component unmounts
  onUnmounted(() => {
    toValue(target).removeEventListener(event, handler)
  })
}

// ✅ Use effectScope to manage side effects
export function useFeature() {
  const scope = effectScope()

  scope.run(() => {
    // All reactive effects are within this scope
    const state = ref(0)
    watch(state, () => { /* ... */ })
    watchEffect(() => { /* ... */ })
  })

  // Clean up all effects
  onUnmounted(() => scope.stop())

  return { /* ... */ }
}
```

---

## Performance optimization

### v-memo

```vue
<!-- ✅ v-memo: cache subtrees to avoid redundant rendering -->
<template>
  <div v-for="item in list" :key="item.id" v-memo="[item.id === selected]">
    <!-- Re-render only when item.id === selected changes -->
    <ExpensiveComponent :item="item" :selected="item.id === selected" />
  </div>
</template>

<!-- ✅ Use together with v-for -->
<template>
  <div
    v-for="item in list"
    :key="item.id"
    v-memo="[item.name, item.status]"
  >
    <!-- Re-render only when name or status changes -->
  </div>
</template>
```

### defineAsyncComponent

```vue
<script setup lang="ts">
import { defineAsyncComponent } from 'vue'

// ✅ Lazy-load components
const HeavyChart = defineAsyncComponent(() =>
  import('./components/HeavyChart.vue')
)

// ✅ Include loading and error states
const AsyncModal = defineAsyncComponent({
  loader: () => import('./components/Modal.vue'),
  loadingComponent: LoadingSpinner,
  errorComponent: ErrorDisplay,
  delay: 200,  // Delay showing loading state (avoid flicker)
  timeout: 3000  // Timeout
})
</script>
```

### KeepAlive

```vue
<template>
  <!-- ✅ Cache dynamic components -->
  <KeepAlive>
    <component :is="currentTab" />
  </KeepAlive>

  <!-- ✅ Specify which components to cache -->
  <KeepAlive include="TabA,TabB">
    <component :is="currentTab" />
  </KeepAlive>

  <!-- ✅ Limit cache size -->
  <KeepAlive :max="10">
    <component :is="currentTab" />
  </KeepAlive>
</template>

<script setup lang="ts">
// KeepAlive component lifecycle hooks
onActivated(() => {
  // When component is activated (restored from cache)
  refreshData()
})

onDeactivated(() => {
  // When component is deactivated (enters cache)
  pauseTimers()
})
</script>
```

### Virtual lists

```vue
<!-- ✅ Use virtual scrolling for large lists -->
<script setup lang="ts">
import { useVirtualList } from '@vueuse/core'

const { list, containerProps, wrapperProps } = useVirtualList(
  items,
  { itemHeight: 50 }
)
</script>
<template>
  <div v-bind="containerProps" style="height: 400px; overflow: auto">
    <div v-bind="wrapperProps">
      <div v-for="item in list" :key="item.data.id" style="height: 50px">
        {{ item.data.name }}
      </div>
    </div>
  </div>
</template>
```

---

## Review Checklist

### Reactivity system
- [ ] Use ref for primitives and reactive for objects (or use ref consistently)
- [ ] Do not destructure reactive objects (or use toRefs)
- [ ] Preserve reactivity when passing props to composables
- [ ] Use shallowRef/shallowReactive to optimize large objects
- [ ] No side effects in computed

### Props & Emits
- [ ] defineProps uses TypeScript type declarations
- [ ] Complex defaults use withDefaults + factory functions
- [ ] defineEmits has complete type definitions
- [ ] Do not modify props directly
- [ ] Consider defineModel to simplify v-model (Vue 3.4+)

### Vue 3.5 new features (when applicable)
- [ ] Use Reactive Props Destructure to simplify props access
- [ ] Use useTemplateRef instead of ref attributes
- [ ] Forms use useId to generate SSR-safe IDs
- [ ] Use onWatcherCleanup to handle complex cleanup logic

### Watchers
- [ ] watch/watchEffect have appropriate cleanup functions
- [ ] Async watch handles race conditions
- [ ] Use flush: 'post' for watchers performing DOM operations
- [ ] Avoid overusing watchers (prefer computed)
- [ ] Consider once: true for one-time watching

### Templates
- [ ] v-for uses unique, stable keys
- [ ] v-if and v-for are not on the same element
- [ ] Event handling uses methods instead of complex inline logic
- [ ] Large lists use virtual scrolling

### Composables
- [ ] Related logic is extracted into composables
- [ ] Composables return reactive references (not .value)
- [ ] Do not wrap pure functions in composables
- [ ] Clean up side effects when components unmount
- [ ] Use effectScope to manage complex side effects

### Performance
- [ ] Split large components into small components
- [ ] Use defineAsyncComponent for lazy loading
- [ ] Avoid unnecessary reactive conversion
- [ ] Use v-memo for expensive list rendering
- [ ] Use KeepAlive to cache dynamic components
