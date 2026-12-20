# Kotlin / Android Code Review Guide

> Kotlin/Android code review guide covering coroutine scope and cancellation, Flow pitfalls, Compose recomposition, null safety, memory leaks, architectural layering, and sealed-class state modeling.

## Table of Contents

- [Coroutines: Scope and Cancellation](#coroutines-scope-and-cancellation)
- [Flow Pitfalls](#flow-pitfalls)
- [Jetpack Compose Recomposition](#jetpack-compose-recomposition)
- [Null Safety Patterns](#null-safety-patterns)
- [Memory Leaks](#memory-leaks)
- [Architecture: ViewModel and Repository](#architecture-viewmodel-and-repository)
- [Sealed Classes and State Management](#sealed-classes-and-state-management)
- [Review Checklist](#review-checklist)

---

## Coroutines: Scope and Cancellation

> 📖 See the [Cross-Language Async and Concurrency Guide](cross-cutting/async-concurrency-patterns.md) for general concurrency patterns and cross-language examples.

### Avoid GlobalScope

```kotlin
// ❌ The GlobalScope lifecycle is uncontrolled; coroutines continue after the Activity/Fragment is destroyed
GlobalScope.launch {
    val data = api.fetchData()
    binding.textView.text = data.title // Crash: view destroyed
}

// ✅ Use viewModelScope; cancellation is automatic when the ViewModel is cleared
class MyViewModel(private val repo: Repository) : ViewModel() {
    fun loadData() {
        viewModelScope.launch {
            val data = repo.fetchData()
            _uiState.value = UiState.Success(data)
        }
    }
}

// ✅ Use lifecycleScope in an Activity/Fragment
class MyActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val data = repo.fetchData()
            binding.textView.text = data.title
        }
    }
}
```

### Do Not Swallow CancellationException

```kotlin
// ❌ Catching all exceptions causes cancellation signals to be lost
viewModelScope.launch {
    try {
        repo.fetchData()
    } catch (e: Exception) {
        // CancellationException is swallowed, preventing coroutine cancellation
        showError(e)
    }
}

// ✅ Re-throw CancellationException
viewModelScope.launch {
    try {
        repo.fetchData()
    } catch (e: CancellationException) {
        throw e // Must rethrow
    } catch (e: Exception) {
        showError(e)
    }
}

// ✅ Alternatively, use catch with ensureActive
viewModelScope.launch {
    try {
        repo.fetchData()
    } catch (e: Exception) {
        ensureActive() // Rethrows if cancelled
        showError(e)
    }
}
```

### CPU-bound Tasks Must Check for Cancellation

```kotlin
// ❌ CPU-intensive computation ignores cancellation and runs to completion even if the coroutine is cancelled
viewModelScope.launch(Dispatchers.Default) {
    for (item in largeList) {
        heavyComputation(item)
    }
}

// ✅ Periodically check isActive or call ensureActive
viewModelScope.launch(Dispatchers.Default) {
    for (item in largeList) {
        ensureActive() // Throws CancellationException if cancelled
        heavyComputation(item)
    }
}

// ✅ Alternatively, use yield to relinquish execution
viewModelScope.launch(Dispatchers.Default) {
    for (item in largeList) {
        yield() // Checks cancellation + yields to other coroutines
        heavyComputation(item)
    }
}
```

### Use runInterruptible for Blocking Operations

```kotlin
// ❌ Calling blocking I/O directly in a coroutine blocks a thread-pool thread
viewModelScope.launch(Dispatchers.IO) {
    val result = blockingLibraryCall() // Blocks IO thread
}

// ✅ Wrap blocking calls with runInterruptible to support interruption on cancellation
viewModelScope.launch(Dispatchers.IO) {
    val result = runInterruptible {
        blockingLibraryCall() // Interrupted on cancellation
    }
}
```

### Choose the Correct Dispatcher

```kotlin
// ❌ CPU-intensive work uses the IO dispatcher (oversized thread pool wastes resources)
viewModelScope.launch(Dispatchers.IO) {
    val bitmap = decodeImage(byteArray) // CPU-bound on IO pool
}

// ✅ Use Default for CPU-intensive work and IO for I/O operations
viewModelScope.launch(Dispatchers.Default) {
    val bitmap = decodeImage(byteArray) // CPU-bound on Default pool
}

// ❌ I/O work uses the Default dispatcher (small thread pool can cause starvation)
viewModelScope.launch(Dispatchers.Default) {
    val response = okHttpClient.newCall(request).execute() // I/O on Default pool
}

// ✅ Use the IO dispatcher for I/O operations
viewModelScope.launch(Dispatchers.IO) {
    val response = okHttpClient.newCall(request).execute()
}
```

### launch vs async

```kotlin
// ❌ async is used only to fire-and-forget; no return value is needed
viewModelScope.launch {
    async { analytics.trackEvent("click") } // Overkill
}

// ✅ Use launch when no return value is needed
viewModelScope.launch {
    launch { analytics.trackEvent("click") }
}

// ✅ Use async when a return value is needed and concurrent execution is possible
viewModelScope.launch {
    val deferredA = async { api.fetchA() }
    val deferredB = async { api.fetchB() }
    val result = combine(deferredA.await(), deferredB.await())
}
```

### Do Not Break Parent-Child Relationships with Job()

```kotlin
// ❌ Job() breaks cancellation propagation from the parent coroutine
viewModelScope.launch {
    launch(Job()) { // Detached from parent scope!
        importantWork() // Will NOT be cancelled when viewModelScope cancels
    }
}

// ✅ Preserve the default parent-child relationship
viewModelScope.launch {
    launch { // Child of viewModelScope
        importantWork() // Cancelled when viewModelScope cancels
    }
}

// ✅ If an independent lifecycle is genuinely needed, manage it explicitly and explain why
class MyManager(private val scope: CoroutineScope) {
    // Independent lifecycle managed by MyManager.shutdown()
    private val managerJob = Job(scope.coroutineContext[Job])
    private val managerScope = scope + managerJob + Dispatchers.IO

    fun shutdown() {
        managerJob.cancel()
    }
}
```

### Correct Use of NonCancellable

```kotlin
// ❌ Wrapping the entire coroutine in withContext(NonCancellable) prevents cancellation
viewModelScope.launch {
    withContext(NonCancellable) { // Entire block is uncancellable!
        val data = repo.fetchData() // Cannot be cancelled
        db.saveData(data) // Cannot be cancelled
        analytics.track("saved")
    }
}

// ✅ Use NonCancellable only for cleanup
viewModelScope.launch {
    try {
        val data = repo.fetchData()
        db.saveData(data)
    } catch (e: CancellationException) {
        throw e
    } finally {
        withContext(NonCancellable) {
            db.cleanup() // Only cleanup is uncancellable
        }
    }
}
```

---

## Flow Pitfalls

### Confusing Cold and Hot Flows

```kotlin
// ❌ Every collect re-executes the flow {} block (misunderstanding cold-flow behavior)
val userFlow = flow {
    emit(api.fetchUser()) // Called once per collector!
}

// Two collectors = two network requests
lifecycleScope.launch { userFlow.collect { } }
lifecycleScope.launch { userFlow.collect { } }

// ✅ Use StateFlow/SharedFlow (hot flows) for shared data
class MyViewModel(private val repo: Repository) : ViewModel() {
    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            _uiState.value = UiState.Success(repo.fetchUser())
        }
    }
}
// Multiple collectors share the same StateFlow
```

### Do Not Switch Context Inside flow {}

```kotlin
// ❌ Using withContext inside a flow builder violates its constraints
val dataFlow = flow {
    withContext(Dispatchers.IO) { // IllegalStateException!
        emit(api.fetchData())
    }
}

// ✅ Use the flowOn operator to switch the upstream context
val dataFlow = flow {
    emit(api.fetchData()) // Runs on IO via flowOn
}.flowOn(Dispatchers.IO)

// ✅ Alternatively, use channelFlow / callbackFlow when a context switch is needed
val dataFlow = channelFlow {
    withContext(Dispatchers.IO) {
        send(api.fetchData()) // send() is safe in channelFlow
    }
}
```

### Collection Must Be Lifecycle-Aware

```kotlin
// ❌ Collecting in an Activity/Fragment without lifecycle awareness
lifecycleScope.launch {
    viewModel.uiState.collect { state ->
        binding.textView.text = state.title // Crash if view destroyed
    }
}

// ✅ Use viewLifecycleOwner.lifecycleScope + repeatOnLifecycle in a Fragment
viewLifecycleOwner.lifecycleScope.launch {
    viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.uiState.collect { state ->
            binding.textView.text = state.title
        }
    }
}

// ✅ Use collectAsStateWithLifecycle in Compose
@Composable
fun MyScreen(viewModel: MyViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // ...
}
```

### Exception Transparency: Use the catch Operator

```kotlin
// ❌ Use try-catch around collect to handle upstream exceptions
viewModelScope.launch {
    try {
        dataFlow.collect { data ->
            processData(data)
        }
    } catch (e: Exception) {
        // This also catches exceptions from processData, not just upstream
        showError(e)
    }
}

// ✅ Use the catch operator to maintain exception transparency
viewModelScope.launch {
    dataFlow
        .catch { e -> showError(e) } // Only catches upstream exceptions
        .collect { data ->
            processData(data) // Exceptions here propagate normally
        }
}
```

### Choosing Between StateFlow and SharedFlow

```kotlin
// ❌ Using SharedFlow to simulate StateFlow loses latest-value semantics
private val _state = MutableSharedFlow<UiState>()
val state: SharedFlow<UiState> = _state

// ✅ Use StateFlow for UI state: always holds a value, and new subscribers receive the latest value immediately
class MyViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()
}

// ✅ For events (one-time notifications), use SharedFlow with replay(0)
class MyViewModel : ViewModel() {
    private val _navigationEvent = MutableSharedFlow<NavTarget>(extraBufferCapacity = 1)
    val navigationEvent: SharedFlow<NavTarget> = _navigationEvent.asSharedFlow()

    fun navigate(target: NavTarget) {
        _navigationEvent.tryEmit(target)
    }
}

// ✅ Channel for one-time events (alternative)
private val _navigationEvent = Channel<NavTarget>(Channel.BUFFERED)
val navigationEvent = _navigationEvent.receiveAsFlow()
```

---

## Jetpack Compose Recomposition

### Unstable Parameters Cause Unnecessary Recomposition

```kotlin
// ❌ Using an unstable class as a parameter prevents Compose from determining whether it changed
data class UserProfile(
    val name: String,
    val friends: List<String>, // Unstable! List is not @Stable
)

@Composable
fun ProfileCard(profile: UserProfile) { // Recomposes even if profile didn't change
    Text(profile.name)
}

// ✅ Annotate with @Immutable or use stable collection types
@Immutable
data class UserProfile(
    val name: String,
    val friends: ImmutableList<String>, // kotlinx.collections.immutable
)

// ✅ Alternatively, extract unstable properties into separate parameters
@Composable
fun ProfileCard(
    name: String, // Stable: String is primitive
    friendCount: Int, // Stable: Int is primitive
) {
    Text(name)
    Text("$friendCount friends")
}
```

### Lambda Instability and Memoization

```kotlin
// ❌ Creating a new lambda on every recomposition causes unnecessary recomposition of child components
@Composable
fun MyScreen(viewModel: MyViewModel) {
    LazyColumn {
        items(items, key = { it.id }) { item ->
            ItemRow(
                item = item,
                onClick = { viewModel.handleClick(item.id) } // New lambda each recomposition!
            )
        }
    }
}

// ✅ Wrap the lambda with remember or expose a stable callback from the ViewModel
@Composable
fun MyScreen(viewModel: MyViewModel) {
    LazyColumn {
        items(items, key = { it.id }) { item ->
            ItemRow(
                item = item,
                onClick = remember(item.id) { { viewModel.handleClick(item.id) } }
            )
        }
    }
}
```

### Use derivedStateOf to Avoid High-Frequency Recomposition

```kotlin
// ❌ Every scroll recomposes the entire component
@Composable
fun ScrollToTopButton(lazyListState: LazyListState) {
    val showButton = lazyListState.firstVisibleItemIndex > 0 // Recomposes on every scroll
    if (showButton) {
        Button(onClick = { /* scroll to top */ }) {
            Text("Top")
        }
    }
}

// ✅ Use derivedStateOf to trigger recomposition only when its result changes
@Composable
fun ScrollToTopButton(lazyListState: LazyListState) {
    val showButton by remember {
        derivedStateOf { lazyListState.firstVisibleItemIndex > 0 }
    }
    if (showButton) {
        Button(onClick = { /* scroll to top */ }) {
            Text("Top")
        }
    }
}
```

### Do Not Perform Side Effects in a Composable Function Body

```kotlin
// ❌ Triggering side effects directly in a Composable body repeats them on every recomposition
@Composable
fun MyScreen(userId: String, viewModel: MyViewModel) {
    viewModel.loadUser(userId) // Called on every recomposition!
    val user by viewModel.user.collectAsStateWithLifecycle()
    Text(user?.name ?: "Loading...")
}

// ✅ Use LaunchedEffect to perform side effects when the key changes
@Composable
fun MyScreen(userId: String, viewModel: MyViewModel) {
    LaunchedEffect(userId) {
        viewModel.loadUser(userId) // Only when userId changes
    }
    val user by viewModel.user.collectAsStateWithLifecycle()
    Text(user?.name ?: "Loading...")
}

// ✅ Use remember { ... } for one-time initialization
@Composable
fun MyScreen(viewModel: MyViewModel) {
    val initialData = remember { viewModel.getInitialData() }
}
```

### State Hoisting

```kotlin
// ❌ State and logic are coupled inside the Composable, preventing reuse and testing
@Composable
fun ToggleButton() {
    var isChecked by remember { mutableStateOf(false) }
    Switch(
        checked = isChecked,
        onCheckedChange = { isChecked = it }
    )
}

// ✅ Hoist state so the caller controls it
@Composable
fun ToggleButton(
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Switch(
        checked = isChecked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
    )
}

// ✅ The caller holds the state
@Composable
fun ParentScreen() {
    var enabled by rememberSaveable { mutableStateOf(false) }
    ToggleButton(
        isChecked = enabled,
        onCheckedChange = { enabled = it },
    )
}
```

---

## Null Safety Patterns

### Avoid the Non-null Assertion Operator !!

```kotlin
// ❌ Non-null assertion: a null value immediately causes an NPE
val user = getUser()!!
val name = user.name!!

// ✅ Safe call + Elvis operator
val name = getUser()?.name ?: "Unknown"

// ✅ requireNotNull provides a meaningful error message
val user = requireNotNull(getUser()) { "User must not be null at this point" }

// ✅ Early return
fun process(user: User?) {
    val nonNullUser = user ?: return
    nonNullUser.doSomething()
}
```

### lateinit vs nullable vs lazy

```kotlin
// ❌ lateinit is used for a potentially null value (incorrect semantics)
lateinit var optionalConfig: Config // Might never be set

// ✅ Use lateinit for a value guaranteed to be initialized before use
class MyActivity : AppCompatActivity() {
    lateinit var binding: ActivityMainBinding // Set in onCreate

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
    }
}

// ✅ Choose nullable or lateinit based on initialization timing
// lateinit: the lifecycle guarantees initialization before use
// nullable: initialization is uncertain and requires a null check
// lazy: guaranteed initialization on first access

class MyViewModel(private val repo: Repository) : ViewModel() {
    // lazy: initialized on first access; thread-safe
    val expensiveObject by lazy { ExpensiveObject(repo) }

    // nullable: may never be initialized
    var cachedData: Data? = null
        private set
}
```

### Java Interoperability: Platform Type Leakage

```kotlin
// ❌ Java returns a platform type (potentially null), but Kotlin treats it as non-null
// Java:
// public User getUser() { return null; }
val name: String = javaService.getUser().name // NPE!

// ✅ Receive Java return values using nullable types
val user: User? = javaService.getUser()
val name = user?.name ?: "Unknown"

// ✅ Wrap the Java API on the Kotlin side to expose safe types
class SafeUserService(private val delegate: JavaUserService) {
    fun getUser(): User? = delegate.getUser() // Explicitly nullable
}
```

---

## Memory Leaks

### Avoid Capturing Context/View in Long-Lived Coroutines

```kotlin
// ❌ The coroutine captures an Activity Context, preventing collection after the Activity is destroyed
class MyActivity : AppCompatActivity() {
    fun loadData() {
        // Leaking Activity via coroutine
        GlobalScope.launch {
            val data = repo.fetchData()
            // 'this' (Activity) is captured
            binding.textView.text = data // Activity leaked!
        }
    }
}

// ✅ Use viewModelScope with lifecycle awareness
class MyViewModel(private val repo: Repository) : ViewModel() {
    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    fun loadData() {
        viewModelScope.launch {
            val data = repo.fetchData()
            _uiState.value = UiState.Success(data) // No Activity reference
        }
    }
}
```

### Unregister Listeners

```kotlin
// ❌ Registers a listener but never unregisters it
class MyFragment : Fragment() {
    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) { }
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) { }
    }

    override fun onResume() {
        super.onResume()
        sensorManager.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_UI)
        // Never unregistered!
    }
}

// ✅ Unregister in onPause/onDestroyView
override fun onResume() {
    super.onResume()
    sensorManager.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_UI)
}

override fun onPause() {
    super.onPause()
    sensorManager.unregisterListener(sensorListener)
}
```

### Cancel Custom CoroutineScope Instances

```kotlin
// ❌ Creates a CoroutineScope but never cancels it
class MyManager(private val scope: CoroutineScope) {
    private val job = SupervisorJob()
    private val managerScope = scope + job + Dispatchers.IO

    fun start() {
        managerScope.launch {
            while (isActive) {
                pollServer()
                delay(5000)
            }
        }
    }
    // Never cancelled! job lives forever.
}

// ✅ Provide a shutdown method and cancel the Job
class MyManager(private val scope: CoroutineScope) {
    private val job = SupervisorJob()
    private val managerScope = scope + job + Dispatchers.IO

    fun start() {
        managerScope.launch {
            while (isActive) {
                pollServer()
                delay(5000)
            }
        }
    }

    fun shutdown() {
        job.cancel()
    }
}

// ✅ Use the built-in viewModelScope directly in a ViewModel; no need to manage its lifecycle manually
class MyViewModel : ViewModel() {
    private val scope = viewModelScope + Dispatchers.IO
    // Automatically cancelled when ViewModel is cleared
}
```

---

## Architecture: ViewModel and Repository

### ViewModel Must Not Expose Mutable State

```kotlin
// ❌ Exposing MutableStateFlow directly allows arbitrary external changes
class MyViewModel : ViewModel() {
    val uiState = MutableStateFlow<UiState>(UiState.Loading) // Mutable!

    fun load() {
        viewModelScope.launch {
            uiState.value = UiState.Success(repo.fetchData())
        }
    }
}

// ✅ Expose an immutable interface while keeping the mutable version internal
class MyViewModel(private val repo: Repository) : ViewModel() {
    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _uiState.value = UiState.Success(repo.fetchData())
        }
    }
}
```

### Move Business Logic into the Repository

```kotlin
// ❌ The ViewModel contains data processing and business rules
class UserViewModel(private val api: Api) : ViewModel() {
    private val _users = MutableStateFlow<List<User>>(emptyList())
    val users: StateFlow<List<User>> = _users.asStateFlow()

    fun loadUsers() {
        viewModelScope.launch {
            val raw = api.getUsers()
            val filtered = raw.filter { it.isActive }
            val sorted = filtered.sortedBy { it.name.lowercase() }
            val enriched = sorted.map { user ->
                user.copy(displayName = "${user.firstName} ${user.lastName}")
            }
            _users.value = enriched
        }
    }
}

// ✅ The ViewModel handles state management only; move logic to the Repository
class UserRepository(private val api: Api) {
    suspend fun getActiveUsersSorted(): List<User> {
        return api.getUsers()
            .filter { it.isActive }
            .sortedBy { it.name.lowercase() }
            .map { it.copy(displayName = "${it.firstName} ${it.lastName}") }
    }
}

class UserViewModel(private val repo: UserRepository) : ViewModel() {
    private val _users = MutableStateFlow<List<User>>(emptyList())
    val users: StateFlow<List<User>> = _users.asStateFlow()

    fun loadUsers() {
        viewModelScope.launch {
            _users.value = repo.getActiveUsersSorted()
        }
    }
}
```

### Single Source of Truth (Offline-First)

```kotlin
// ❌ The ViewModel fetches directly from the network, with no cache or offline support
class MyViewModel(private val api: Api) : ViewModel() {
    fun load() {
        viewModelScope.launch {
            _uiState.value = UiState.Success(api.fetchData())
        }
    }
}

// ✅ The Repository is the single source of truth: show local cached data before refreshing from the network
class MyRepository(
    private val api: Api,
    private val dao: DataDao,
) {
    val data: Flow<List<Data>> = dao.getAll()
        .map { entities -> entities.map { it.toDomain() } }

    suspend fun refresh() {
        val remote = api.fetchData()
        dao.replaceAll(remote.map { it.toEntity() })
    }
}

class MyViewModel(private val repo: MyRepository) : ViewModel() {
    val uiState = repo.data.map { UiState.Success(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState.Loading)

    fun refresh() {
        viewModelScope.launch { repo.refresh() }
    }
}
```

### Use Cases for Complex Business Logic

```kotlin
// ❌ Repository method names become verb phrases and responsibilities grow
class OrderRepository {
    suspend fun validateAndSubmitOrder(order: Order) { }
    suspend fun calculateOrderTotalWithDiscounts(order: Order): Money { }
    suspend fun checkInventoryAndReserve(items: List<Item>) { }
}

// ✅ Encapsulate complex business logic in a Use Case; the Repository handles data access only
class SubmitOrderUseCase(
    private val orderRepo: OrderRepository,
    private val inventoryRepo: InventoryRepository,
    private val paymentRepo: PaymentRepository,
) {
    suspend operator fun invoke(order: Order): Result<OrderConfirmation> {
        val validated = order.validate()
        inventoryRepo.reserve(validated.items)
        val total = CalculateOrderTotalUseCase().invoke(validated)
        return paymentRepo.charge(total).map { confirmation ->
            orderRepo.save(validated.copy(status = OrderStatus.CONFIRMED))
            confirmation
        }
    }
}

class OrderRepository {
    suspend fun save(order: Order) { }
    suspend fun getById(id: String): Order? { }
    fun observeOrders(): Flow<List<Order>> { }
}
```

---

## Sealed Classes and State Management

### UI State Modeling: Make Impossible States Unrepresentable

```kotlin
// ❌ Combining nullable values to represent state can produce invalid combinations
data class UiState(
    val isLoading: Boolean = false,
    val data: List<Item>? = null,
    val error: String? = null,
)
// Invalid: isLoading=true AND error != null
// Invalid: data != null AND error != null

// ✅ Model state with sealed classes so states are mutually exclusive
sealed interface UiState {
    data object Loading : UiState
    data class Success(val data: List<Item>) : UiState
    data class Error(val message: String, val cause: Throwable? = null) : UiState
}

class MyViewModel(private val repo: Repository) : ViewModel() {
    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()
}

// ✅ Exhaustive when in Compose
@Composable
fun MyScreen(viewModel: MyViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    when (state) {
        is UiState.Loading -> CircularProgressIndicator()
        is UiState.Success -> DataList((state as UiState.Success).data)
        is UiState.Error -> ErrorMessage((state as UiState.Error).message)
    }
}
```

### Navigation Event Modeling

```kotlin
// ❌ Enums or strings represent navigation events but cannot carry parameters
sealed class NavEvent {
    object ToDetail : NavEvent()
    object ToSettings : NavEvent()
}
// How to pass orderId to ToDetail?

// ✅ Sealed classes carry type-safe parameters
sealed interface NavEvent {
    data class ToDetail(val orderId: String) : NavEvent
    data class ToSettings(val tab: SettingsTab) : NavEvent
    data class ToProfile(val userId: String, val mode: ProfileMode) : NavEvent
}

// ✅ Handle navigation events
navController.handleNavEvent { event ->
    when (event) {
        is NavEvent.ToDetail -> navController.navigate(DetailRoute(event.orderId))
        is NavEvent.ToSettings -> navController.navigate(SettingsRoute(event.tab))
        is NavEvent.ToProfile -> navController.navigate(ProfileRoute(event.userId, event.mode))
    }
}
```

### Wrapping Network Results

```kotlin
// ❌ Using Result? or nullable to represent network results loses error information
suspend fun fetchUser(id: String): User? {
    return try {
        api.getUser(id)
    } catch (e: Exception) {
        null // What went wrong?
    }
}

// ✅ Wrap network results in a sealed class
sealed interface NetworkResult<out T> {
    data class Success<T>(val data: T) : NetworkResult<T>
    data class Error(val code: Int, val message: String) : NetworkResult<Nothing>
    data class Exception(val cause: Throwable) : NetworkResult<Nothing>
}

suspend fun fetchUser(id: String): NetworkResult<User> {
    return try {
        val response = api.getUser(id)
        if (response.isSuccessful) {
            NetworkResult.Success(response.body()!!)
        } else {
            NetworkResult.Error(response.code(), response.message())
        }
    } catch (e: Exception) {
        NetworkResult.Exception(e)
    }
}

// ✅ Map to UI state in the ViewModel
fun loadUser(id: String) {
    viewModelScope.launch {
        when (val result = repo.fetchUser(id)) {
            is NetworkResult.Success -> _uiState.value = UiState.Success(result.data)
            is NetworkResult.Error -> _uiState.value = UiState.Error("Server error: ${result.code}")
            is NetworkResult.Exception -> _uiState.value = UiState.Error(result.cause.message ?: "Unknown")
        }
    }
}
```

---

## Review Checklist

### Coroutines

- [ ] Do not use `GlobalScope`; use `viewModelScope` / `lifecycleScope`
- [ ] `CancellationException` is re-thrown correctly rather than swallowed
- [ ] Use `Dispatchers.Default` for CPU-intensive tasks and `Dispatchers.IO` for I/O operations
- [ ] Long-running CPU tasks periodically call `ensureActive()` or `yield()`
- [ ] Wrap blocking calls with `runInterruptible`
- [ ] Do not break parent-child coroutine relationships with `Job()`
- [ ] Use `NonCancellable` only for cleanup in `finally` blocks
- [ ] Use `launch` when no return value is needed, and `async` for concurrent results

### Flow

- [ ] Understand the difference between cold flows (`flow {}`) and hot flows (`StateFlow`/`SharedFlow`)
- [ ] Do not use `withContext` inside a `flow {}` builder; use the `flowOn` operator
- [ ] Use `collect` with `repeatOnLifecycle` or `collectAsStateWithLifecycle`
- [ ] Handle exceptions with the `.catch` operator rather than wrapping `collect` in `try-catch`
- [ ] Use `StateFlow` for UI state and `SharedFlow` or `Channel` for one-time events

### Compose

- [ ] Composable parameters use stable types to avoid unnecessary recomposition
- [ ] Wrap lambda parameters with `remember` to avoid creating new instances on every recomposition
- [ ] Use `derivedStateOf` for derived state to avoid high-frequency recomposition
- [ ] Use `LaunchedEffect` / `SideEffect` for side effects instead of invoking them directly in function bodies
- [ ] Hoist state correctly so Composables are stateless and reusable

### Null Safety

- [ ] Avoid overusing the non-null assertion `!!`; use safe calls `?.` or the Elvis operator `?:`
- [ ] Use `lateinit` only for properties whose initialization is guaranteed by the lifecycle
- [ ] Receive Java interoperability return values using nullable types
- [ ] Use `lazy` for expensive objects initialized on first access

### Memory Leaks

- [ ] Coroutines do not capture short-lived objects such as `Context` / `View`
- [ ] Unregister listeners correctly in `onPause` / `onDestroyView`
- [ ] Custom `CoroutineScope` instances provide a cancellation mechanism
- [ ] Singletons do not hold references to `Activity` / `Fragment`

### Architecture

- [ ] ViewModel does not expose `MutableStateFlow` / `MutableLiveData`; use immutable interfaces
- [ ] Move business logic into Repository / Use Case; ViewModel handles state management only
- [ ] Implement offline-first behavior with the Repository as the single source of truth
- [ ] Encapsulate complex business logic in separate Use Case classes

### Sealed Classes and State

- [ ] Model UI state with sealed classes to make impossible states unrepresentable
- [ ] Use sealed classes for navigation events carrying type-safe parameters
- [ ] Wrap network request results in sealed classes without losing error information
- [ ] `when` expressions cover all branches (exhaustive check)
