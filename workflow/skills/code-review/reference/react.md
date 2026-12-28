# React Code Review Guide

React review focus: Hooks rules, moderation in performance optimization, component design, and modern React 19/RSC patterns.

## Contents

- [Basic Hooks rules](#basic-hooks-rules)
- [useEffect patterns](#useeffect-patterns)
- [useMemo / useCallback](#usememo--usecallback)
- [Component design](#component-design)
- [Error Boundaries & Suspense](#error-boundaries--suspense)
- [Server Components (RSC)](#server-components-rsc)
- [React 19 Actions & Forms](#react-19-actions--forms)
- [Suspense & Streaming SSR](#suspense--streaming-ssr)
- [TanStack Query v5](#tanstack-query-v5)
- [Review Checklists](#review-checklists)

---

## Basic Hooks rules

```tsx
// ❌ Conditional Hooks calls — violates Hooks rules
function BadComponent({ isLoggedIn }) {
  if (isLoggedIn) {
    const [user, setUser] = useState(null);  // Error!
  }
  return <div>...</div>;
}

// ✅ Hooks must be called at the component's top level
function GoodComponent({ isLoggedIn }) {
  const [user, setUser] = useState(null);
  if (!isLoggedIn) return <LoginPrompt />;
  return <div>{user?.name}</div>;
}
```

---

## useEffect patterns

```tsx
// ❌ Missing or incomplete dependency array
function BadEffect({ userId }) {
  const [user, setUser] = useState(null);
  useEffect(() => {
    fetchUser(userId).then(setUser);
  }, []);  // Missing userId dependency!
}

// ✅ Complete dependency array
function GoodEffect({ userId }) {
  const [user, setUser] = useState(null);
  useEffect(() => {
    let cancelled = false;
    fetchUser(userId).then(data => {
      if (!cancelled) setUser(data);
    });
    return () => { cancelled = true; };  // Cleanup function
  }, [userId]);
}

// ❌ useEffect for derived state (anti-pattern)
function BadDerived({ items }) {
  const [filteredItems, setFilteredItems] = useState([]);
  useEffect(() => {
    setFilteredItems(items.filter(i => i.active));
  }, [items]);  // Unnecessary effect and extra render
  return <List items={filteredItems} />;
}

// ✅ Calculate directly during rendering or use useMemo
function GoodDerived({ items }) {
  const filteredItems = useMemo(
    () => items.filter(i => i.active),
    [items]
  );
  return <List items={filteredItems} />;
}

// ❌ useEffect for responding to events
function BadEventEffect() {
  const [query, setQuery] = useState('');
  useEffect(() => {
    if (query) {
      analytics.track('search', { query });  // Should be in an event handler
    }
  }, [query]);
}

// ✅ Execute side effects in event handlers
function GoodEvent() {
  const [query, setQuery] = useState('');
  const handleSearch = (q: string) => {
    setQuery(q);
    analytics.track('search', { query: q });
  };
}
```

---

## useMemo / useCallback

```tsx
// ❌ Over-optimization — constants do not need useMemo
function OverOptimized() {
  const config = useMemo(() => ({ timeout: 5000 }), []);  // Pointless
  const handleClick = useCallback(() => {
    console.log('clicked');
  }, []);  // Pointless if not passed to a memoized component
}

// ✅ Optimize only when necessary
function ProperlyOptimized() {
  const config = { timeout: 5000 };  // Define simple objects directly
  const handleClick = () => console.log('clicked');
}

// ❌ useCallback dependencies always change
function BadCallback({ data }) {
  // data is a new object every render, making useCallback ineffective
  const process = useCallback(() => {
    return data.map(transform);
  }, [data]);
}

// ✅ Combine useMemo and useCallback with React.memo
const MemoizedChild = React.memo(function Child({ onClick, items }) {
  return <div onClick={onClick}>{items.length}</div>;
});

function Parent({ rawItems }) {
  const items = useMemo(() => processItems(rawItems), [rawItems]);
  const handleClick = useCallback(() => {
    console.log(items.length);
  }, [items]);
  return <MemoizedChild onClick={handleClick} items={items} />;
}
```

---

## Component design

```tsx
// ❌ Define a component inside another component — creates a new component each render
function BadParent() {
  function ChildComponent() {  // A new function every render!
    return <div>child</div>;
  }
  return <ChildComponent />;
}

// ✅ Define components outside
function ChildComponent() {
  return <div>child</div>;
}
function GoodParent() {
  return <ChildComponent />;
}

// ❌ Props always have new object references
function BadProps() {
  return (
    <MemoizedComponent
      style={{ color: 'red' }}  // New object every render
      onClick={() => {}}         // New function every render
    />
  );
}

// ✅ Stable references
const style = { color: 'red' };
function GoodProps() {
  const handleClick = useCallback(() => {}, []);
  return <MemoizedComponent style={style} onClick={handleClick} />;
}
```

---

## Error Boundaries & Suspense

```tsx
// ❌ No error boundary
function BadApp() {
  return (
    <Suspense fallback={<Loading />}>
      <DataComponent />  {/* An error will crash the entire application */}
    </Suspense>
  );
}

// ✅ Error Boundary wraps Suspense
function GoodApp() {
  return (
    <ErrorBoundary fallback={<ErrorUI />}>
      <Suspense fallback={<Loading />}>
        <DataComponent />
      </Suspense>
    </ErrorBoundary>
  );
}
```

---

## Server Components (RSC)

```tsx
// ❌ Use client-side features in a Server Component
// app/page.tsx (Server Component by default)
function BadServerComponent() {
  const [count, setCount] = useState(0);  // Error! No hooks in RSC
  return <button onClick={() => setCount(c => c + 1)}>{count}</button>;
}

// ✅ Extract interactive logic to a Client Component
// app/counter.tsx
'use client';
function Counter() {
  const [count, setCount] = useState(0);
  return <button onClick={() => setCount(c => c + 1)}>{count}</button>;
}

// app/page.tsx (Server Component)
async function GoodServerComponent() {
  const data = await fetchData();  // Can await directly
  return (
    <div>
      <h1>{data.title}</h1>
      <Counter />  {/* Client component */}
    </div>
  );
}

// ❌ Misplaced 'use client' — entire tree becomes client-side
// layout.tsx
'use client';  // This makes all child components client components
export default function Layout({ children }) { ... }

// ✅ Use 'use client' only on components requiring interactivity
// Isolate client logic in leaf components
```

---

## React 19 Actions & Forms

React 19 introduced Actions and new form-handling Hooks to simplify asynchronous operations and optimistic updates.

### useActionState

```tsx
// ❌ Traditional approach: multiple state variables
function OldForm() {
  const [isPending, setIsPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [data, setData] = useState(null);

  const handleSubmit = async (formData: FormData) => {
    setIsPending(true);
    setError(null);
    try {
      const result = await submitForm(formData);
      setData(result);
    } catch (e) {
      setError(e.message);
    } finally {
      setIsPending(false);
    }
  };
}

// ✅ React 19: unified management with useActionState
import { useActionState } from 'react';

function NewForm() {
  const [state, formAction, isPending] = useActionState(
    async (prevState, formData: FormData) => {
      try {
        const result = await submitForm(formData);
        return { success: true, data: result };
      } catch (e) {
        return { success: false, error: e.message };
      }
    },
    { success: false, data: null, error: null }
  );

  return (
    <form action={formAction}>
      <input name="email" />
      <button disabled={isPending}>
        {isPending ? 'Submitting...' : 'Submit'}
      </button>
      {state.error && <p className="error">{state.error}</p>}
    </form>
  );
}
```

### useFormStatus

```tsx
// ❌ Pass form state through props
function BadSubmitButton({ isSubmitting }) {
  return <button disabled={isSubmitting}>Submit</button>;
}

// ✅ useFormStatus accesses parent <form> state without props
import { useFormStatus } from 'react-dom';

function SubmitButton() {
  const { pending, data, method, action } = useFormStatus();
  // Note: must be used inside a child component of <form>
  return (
    <button disabled={pending}>
      {pending ? 'Submitting...' : 'Submit'}
    </button>
  );
}

// ❌ Calling useFormStatus in a sibling of the form does not work
function BadForm() {
  const { pending } = useFormStatus();  // Cannot access the state here!
  return (
    <form action={action}>
      <button disabled={pending}>Submit</button>
    </form>
  );
}

// ✅ useFormStatus must be inside a child of the form
function GoodForm() {
  return (
    <form action={action}>
      <SubmitButton />  {/* useFormStatus is called inside here */}
    </form>
  );
}
```

### useOptimistic

```tsx
// ❌ Wait for server response before updating the UI
function SlowLike({ postId, likes }) {
  const [likeCount, setLikeCount] = useState(likes);
  const [isPending, setIsPending] = useState(false);

  const handleLike = async () => {
    setIsPending(true);
    const newCount = await likePost(postId);  // Wait...
    setLikeCount(newCount);
    setIsPending(false);
  };
}

// ✅ useOptimistic gives immediate feedback and automatically rolls back on failure
import { useOptimistic } from 'react';

function FastLike({ postId, likes }) {
  const [optimisticLikes, addOptimisticLike] = useOptimistic(
    likes,
    (currentLikes, increment: number) => currentLikes + increment
  );

  const handleLike = async () => {
    addOptimisticLike(1);  // Update UI immediately
    try {
      await likePost(postId);  // Synchronize in the background
    } catch {
      // React automatically rolls back to the original likes value
    }
  };

  return <button onClick={handleLike}>{optimisticLikes} likes</button>;
}
```

### Server Actions (Next.js 15+)

```tsx
// ❌ Call API from the client
'use client';
function ClientForm() {
  const handleSubmit = async (formData: FormData) => {
    const res = await fetch('/api/submit', {
      method: 'POST',
      body: formData,
    });
    // ...
  };
}

// ✅ Server Action + useActionState
// actions.ts
'use server';
export async function createPost(prevState: any, formData: FormData) {
  const title = formData.get('title');
  await db.posts.create({ title });
  revalidatePath('/posts');
  return { success: true };
}

// form.tsx
'use client';
import { createPost } from './actions';

function PostForm() {
  const [state, formAction, isPending] = useActionState(createPost, null);
  return (
    <form action={formAction}>
      <input name="title" />
      <SubmitButton />
    </form>
  );
}
```

---

## Suspense & Streaming SSR

Suspense and Streaming are core React 18+ features, widely used in 2025 frameworks such as Next.js 15.

### Basic Suspense

```tsx
// ❌ Traditional loading state management
function OldComponent() {
  const [data, setData] = useState(null);
  const [isLoading, setIsLoading] = useState(true);

  useEffect(() => {
    fetchData().then(setData).finally(() => setIsLoading(false));
  }, []);

  if (isLoading) return <Spinner />;
  return <DataView data={data} />;
}

// ✅ Suspense provides declarative loading states
function NewComponent() {
  return (
    <Suspense fallback={<Spinner />}>
      <DataView />  {/* Internally uses use() or Suspense-compatible data fetching */}
    </Suspense>
  );
}
```

### Multiple independent Suspense boundaries

```tsx
// ❌ Single boundary — all content loads together
function BadLayout() {
  return (
    <Suspense fallback={<FullPageSpinner />}>
      <Header />
      <MainContent />  {/* Slow */}
      <Sidebar />      {/* Fast */}
    </Suspense>
  );
}

// ✅ Independent boundaries — each part streams independently
function GoodLayout() {
  return (
    <>
      <Header />  {/* Display immediately */}
      <div className="flex">
        <Suspense fallback={<ContentSkeleton />}>
          <MainContent />  {/* Load independently */}
        </Suspense>
        <Suspense fallback={<SidebarSkeleton />}>
          <Sidebar />      {/* Load independently */}
        </Suspense>
      </div>
    </>
  );
}
```

### Next.js 15 Streaming

```tsx
// app/page.tsx - Automatic streaming
export default async function Page() {
  // This await does not block the entire page
  const data = await fetchSlowData();
  return <div>{data}</div>;
}

// app/loading.tsx - Automatic Suspense boundary
export default function Loading() {
  return <Skeleton />;
}
```

### use() Hook (React 19)

```tsx
// ✅ Read a Promise inside a component
import { use } from 'react';

function Comments({ commentsPromise }) {
  const comments = use(commentsPromise);  // Automatically triggers Suspense
  return (
    <ul>
      {comments.map(c => <li key={c.id}>{c.text}</li>)}
    </ul>
  );
}

// Parent creates the Promise, child consumes it
function Post({ postId }) {
  const commentsPromise = fetchComments(postId);  // Do not await
  return (
    <article>
      <PostContent id={postId} />
      <Suspense fallback={<CommentsSkeleton />}>
        <Comments commentsPromise={commentsPromise} />
      </Suspense>
    </article>
  );
}
```

---

## TanStack Query v5

TanStack Query is the most popular data-fetching library in the React ecosystem; v5 is the current stable version.

### Basic configuration

```tsx
// ❌ Unsuitable default configuration
const queryClient = new QueryClient();  // Defaults may not be appropriate

// ✅ Recommended production configuration
const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 1000 * 60 * 5,  // Data considered fresh for 5 minutes
      gcTime: 1000 * 60 * 30,    // Garbage collection after 30 minutes (renamed in v5)
      retry: 3,
      refetchOnWindowFocus: false,  // Decide based on requirements
    },
  },
});
```

### queryOptions (introduced in v5)

```tsx
// ❌ Duplicate queryKey and queryFn definitions
function Component1() {
  const { data } = useQuery({
    queryKey: ['users', userId],
    queryFn: () => fetchUser(userId),
  });
}

function prefetchUser(queryClient, userId) {
  queryClient.prefetchQuery({
    queryKey: ['users', userId],  // Duplicate!
    queryFn: () => fetchUser(userId),  // Duplicate!
  });
}

// ✅ queryOptions centralizes definitions and ensures type safety
import { queryOptions } from '@tanstack/react-query';

const userQueryOptions = (userId: string) =>
  queryOptions({
    queryKey: ['users', userId],
    queryFn: () => fetchUser(userId),
  });

function Component1({ userId }) {
  const { data } = useQuery(userQueryOptions(userId));
}

function prefetchUser(queryClient, userId) {
  queryClient.prefetchQuery(userQueryOptions(userId));
}

// getQueryData is also type-safe
const user = queryClient.getQueryData(userQueryOptions(userId).queryKey);
```

### Common pitfalls

```tsx
// ❌ staleTime of 0 causes excessive requests
useQuery({
  queryKey: ['data'],
  queryFn: fetchData,
  // staleTime defaults to 0; refetch on every component mount
});

// ✅ Set a reasonable staleTime
useQuery({
  queryKey: ['data'],
  queryFn: fetchData,
  staleTime: 1000 * 60,  // Do not refetch within one minute
});

// ❌ Use unstable references in queryFn
function BadQuery({ filters }) {
  useQuery({
    queryKey: ['items'],  // queryKey does not include filters!
    queryFn: () => fetchItems(filters),  // Changing filters will not trigger a refetch
  });
}

// ✅ queryKey includes every parameter affecting the data
function GoodQuery({ filters }) {
  useQuery({
    queryKey: ['items', filters],  // filters is part of queryKey
    queryFn: () => fetchItems(filters),
  });
}
```

### useSuspenseQuery

> **Important limitation:** useSuspenseQuery differs significantly from useQuery; understand the limitations before choosing.

#### Limitations of useSuspenseQuery

| Feature | useQuery | useSuspenseQuery |
|------|----------|------------------|
| `enabled` option | ✅ Supported | ❌ Not supported |
| `placeholderData` | ✅ Supported | ❌ Not supported |
| `data` type | `T \| undefined` | `T` (guaranteed value) |
| Error handling | `error` property | Thrown to Error Boundary |
| Loading state | `isLoading` property | Suspends to Suspense |

#### Alternative when enabled is unsupported

```tsx
// ❌ Use useQuery + enabled for conditional queries
function BadSuspenseQuery({ userId }) {
  const { data } = useSuspenseQuery({
    queryKey: ['user', userId],
    queryFn: () => fetchUser(userId),
    enabled: !!userId,  // useSuspenseQuery does not support enabled!
  });
}

// ✅ Component composition for conditional rendering
function GoodSuspenseQuery({ userId }) {
  // useSuspenseQuery guarantees data is T rather than T | undefined
  const { data } = useSuspenseQuery({
    queryKey: ['user', userId],
    queryFn: () => fetchUser(userId),
  });
  return <UserProfile user={data} />;
}

function Parent({ userId }) {
  if (!userId) return <NoUserSelected />;
  return (
    <Suspense fallback={<UserSkeleton />}>
      <GoodSuspenseQuery userId={userId} />
    </Suspense>
  );
}
```

#### Error handling differences

```tsx
// ❌ useSuspenseQuery has no error property
function BadErrorHandling() {
  const { data, error } = useSuspenseQuery({...});
  if (error) return <Error />;  // error is always null!
}

// ✅ Handle errors using Error Boundary
function GoodErrorHandling() {
  return (
    <ErrorBoundary fallback={<ErrorMessage />}>
      <Suspense fallback={<Loading />}>
        <DataComponent />
      </Suspense>
    </ErrorBoundary>
  );
}

function DataComponent() {
  // Errors will be thrown to the Error Boundary
  const { data } = useSuspenseQuery({
    queryKey: ['data'],
    queryFn: fetchData,
  });
  return <Display data={data} />;
}
```

#### When to choose useSuspenseQuery

```tsx
// ✅ Suitable scenarios:
// 1. Data is always required (unconditional query)
// 2. Component must have data before rendering
// 3. Use React 19 Suspense patterns
// 4. Server components and client hydration

// ❌ Unsuitable scenarios:
// 1. Conditional queries (triggered by user actions)
// 2. Need placeholderData or initial data
// 3. Need to handle loading/error states inside the component
// 4. Multiple queries depend on one another

// ✅ Use useSuspenseQueries for multiple independent queries
function MultipleQueries({ userId }) {
  const [userQuery, postsQuery] = useSuspenseQueries({
    queries: [
      { queryKey: ['user', userId], queryFn: () => fetchUser(userId) },
      { queryKey: ['posts', userId], queryFn: () => fetchPosts(userId) },
    ],
  });
  // Both queries run concurrently; component renders after both complete
  return <Profile user={userQuery.data} posts={postsQuery.data} />;
}
```

### Optimistic updates (simplified in v5)

```tsx
// ❌ Manually manage cache for optimistic updates (complex)
const mutation = useMutation({
  mutationFn: updateTodo,
  onMutate: async (newTodo) => {
    await queryClient.cancelQueries({ queryKey: ['todos'] });
    const previousTodos = queryClient.getQueryData(['todos']);
    queryClient.setQueryData(['todos'], (old) => [...old, newTodo]);
    return { previousTodos };
  },
  onError: (err, newTodo, context) => {
    queryClient.setQueryData(['todos'], context.previousTodos);
  },
  onSettled: () => {
    queryClient.invalidateQueries({ queryKey: ['todos'] });
  },
});

// ✅ v5 simplification: use variables for optimistic UI
function TodoList() {
  const { data: todos } = useQuery(todosQueryOptions);
  const { mutate, variables, isPending } = useMutation({
    mutationFn: addTodo,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['todos'] });
    },
  });

  return (
    <ul>
      {todos?.map(todo => <TodoItem key={todo.id} todo={todo} />)}
      {/* Optimistically display the todo being added */}
      {isPending && <TodoItem todo={variables} isOptimistic />}
    </ul>
  );
}
```

### v5 status field changes

```tsx
// v4: isLoading indicates first load or subsequent fetch
// v5: isPending indicates no data; isLoading = isPending && isFetching

const { data, isPending, isFetching, isLoading } = useQuery({...});

// isPending: no data in cache (initial load)
// isFetching: request in progress (including background refresh)
// isLoading: isPending && isFetching (initial loading)

// ❌ Migrate v4 code directly
if (isLoading) return <Spinner />;  // Behavior may differ in v5

// ✅ Make intent explicit
if (isPending) return <Spinner />;  // Display loading when there is no data
// Or
if (isLoading) return <Spinner />;  // Initial load in progress
```

---

## Review Checklists

### Hooks rules

- [ ] Hooks are called at the top level of components/custom Hooks
- [ ] Hooks are not called inside conditions or loops
- [ ] useEffect dependency arrays are complete
- [ ] useEffect has cleanup functions (subscriptions/timers/requests)
- [ ] useEffect is not used to calculate derived state

### Performance optimization (moderation principle)

- [ ] useMemo/useCallback are used only where genuinely needed
- [ ] React.memo is paired with stable props references
- [ ] Child components are not defined inside components
- [ ] New objects/functions are not created in JSX (unless passed to a non-memoized component)
- [ ] Long lists are virtualized (react-window/react-virtual)

### Component design

- [ ] Components have a single responsibility and no more than 200 lines
- [ ] Logic is separated from presentation (custom Hooks)
- [ ] Props interfaces are clear and use TypeScript
- [ ] Avoid props drilling (consider Context or composition)

### State management

- [ ] Keep state local (minimum necessary scope)
- [ ] Use useReducer for complex state
- [ ] Use Context or a state library for global state
- [ ] Avoid unnecessary state (derive rather than store)

### Error handling

- [ ] Critical areas have Error Boundaries
- [ ] Suspense is used with Error Boundaries
- [ ] Asynchronous operations handle errors

### Server Components (RSC)

- [ ] 'use client' is used only for components requiring interactivity
- [ ] Server Components do not use Hooks/event handlers
- [ ] Client components are placed at leaf nodes where possible
- [ ] Data fetching happens in Server Components

### React 19 Forms

- [ ] Use useActionState instead of multiple useState calls
- [ ] useFormStatus is called in a form child component
- [ ] useOptimistic is not used for critical business operations (payments, etc.)
- [ ] Server Actions are correctly marked 'use server'

### Suspense & Streaming

- [ ] Suspense boundaries are divided according to user experience requirements
- [ ] Each Suspense has a corresponding Error Boundary
- [ ] Provide meaningful fallbacks (skeleton > Spinner)
- [ ] Avoid awaiting slow data at layout level

### TanStack Query

- [ ] queryKey includes all parameters affecting data
- [ ] Set a reasonable staleTime (not default 0)
- [ ] useSuspenseQuery does not use enabled
- [ ] Invalidate relevant queries after mutation succeeds
- [ ] Understand isPending versus isLoading

### Testing

- [ ] Use @testing-library/react
- [ ] Query elements with screen
- [ ] Use userEvent instead of fireEvent
- [ ] Prefer *ByRole queries
- [ ] Test behavior rather than implementation details
