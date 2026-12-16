const { test } = require('node:test')
const assert = require('node:assert/strict')
const publish = require('./publish-android-release.cjs')

function fixture({ manifestTag = 'android-v1.0.0', conflictTag = null } = {}) {
  const manifest = JSON.stringify({ android: { tag: manifestTag } }, null, 2) + '\n'
  const state = {
    files: { 'releases/latest-release.json': manifest },
    head: 'head-1', commits: [], blobs: {}, tree: [], releases: [], conflict: false, invalid: null,
    tagName: 'android-v1.0.1', conflictTag,
  }
  const github = { rest: {
    repos: {
      getContent: async ({ owner, repo, path, ref }) => {
        assert.equal(owner, 'AMWolfstein')
        assert.equal(repo, 'Sistrum')
        assert.equal(path, 'releases/latest-release.json')
        assert.equal(ref, state.head)
        return { data: { content: Buffer.from(state.files[path]).toString('base64') } }
      },
      getReleaseByTag: async ({ owner, repo, tag }) => {
        state.releases.push(tag)
        if (state.invalid === 'missing') throw Object.assign(new Error('Not found'), { status: 404 })
        return { data: {
          tag_name: state.invalid === 'mismatch' ? 'android-v9.9.9' : tag,
          draft: state.invalid === 'draft',
          prerelease: state.invalid === 'apk',
          published_at: state.invalid === 'unpublished' ? null : '2026-12-16T00:00:00Z',
          body: '',
          assets: state.invalid === 'apk'
            ? [{ name: 'SHA256SUMS', state: 'uploaded' }]
            : [{ name: `Sistrum-mobile-${tag}.apk`, state: 'uploaded' }],
        } }
      },
    },
    git: {
      getRef: async ({ owner, repo, ref }) => {
        assert.equal(owner, 'AMWolfstein')
        assert.equal(repo, 'Sistrum')
        assert.equal(ref, 'heads/main')
        return { data: { object: { sha: state.head } } }
      },
      getCommit: async ({ owner, repo, commit_sha }) => {
        assert.equal(commit_sha, state.head)
        return { data: { tree: { sha: 'base-tree' } } }
      },
      createBlob: async ({ content }) => {
        const sha = `blob-${Object.keys(state.blobs).length}`
        state.blobs[sha] = content
        return { data: { sha } }
      },
      createTree: async ({ tree }) => { state.tree = tree; return { data: { sha: 'new-tree' } } },
      createCommit: async args => { state.commits.push(args); return { data: { sha: 'new-commit' } } },
      updateRef: async ({ ref, force }) => {
        assert.equal(ref, 'heads/main')
        assert.equal(force, false)
        if (state.conflict) {
          state.conflict = false
          state.head = 'head-2'
          const current = JSON.parse(state.files['releases/latest-release.json'])
          current.concurrent = true
          if (state.conflictTag) current.android.tag = state.conflictTag
          state.files['releases/latest-release.json'] = JSON.stringify(current, null, 2) + '\n'
          throw Object.assign(new Error('Conflict'), { status: 422 })
        }
        for (const entry of state.tree) state.files[entry.path] = state.blobs[entry.sha]
      },
    },
  } }
  return { state, run: options => publish({ github, context: { repo: { owner: 'AMWolfstein', repo: 'Sistrum' } }, tag: state.tagName, ...options }) }
}

test('advances the Android update manifest for a 1.x release', async () => {
  const { state, run } = fixture()
  await run({})
  assert.equal(state.commits.length, 1)
  assert.equal(state.commits[0].message, 'chore(release): publish android-v1.0.1 update manifest')
  assert.deepEqual(state.commits[0].parents, ['head-1'])
  assert.deepEqual(state.tree, [{ path: 'releases/latest-release.json', mode: '100644', type: 'blob', sha: 'blob-0' }])
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(manifest.android.tag, 'android-v1.0.1')
  assert.deepEqual(state.releases, ['android-v1.0.1'])
  await run({})
  assert.equal(state.commits.length, 1, 'an unchanged manifest must not create a commit')
})

test('does not roll back the manifest when an older release finishes late', async () => {
  const { state, run } = fixture({ manifestTag: 'android-v1.0.10' })
  await run({ tag: 'android-v1.0.9' })
  assert.equal(state.commits.length, 0)
  assert.equal(Object.keys(state.blobs).length, 0)
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(manifest.android.tag, 'android-v1.0.10')
  assert.deepEqual(state.releases, ['android-v1.0.9'])
})

test('compares version components numerically when advancing the manifest', async () => {
  const { state, run } = fixture({ manifestTag: 'android-v1.0.9' })
  await run({ tag: 'android-v1.0.10' })
  assert.equal(state.commits.length, 1)
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(manifest.android.tag, 'android-v1.0.10')
})

test('does not overwrite a newer pointer written while an older release retries', async () => {
  const { state, run } = fixture({ conflictTag: 'android-v1.0.2' })
  state.conflict = true
  await run({ tag: 'android-v1.0.1' })
  assert.equal(state.commits.length, 1)
  assert.equal(Object.keys(state.blobs).length, 1)
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(manifest.android.tag, 'android-v1.0.2')
  assert.equal(manifest.concurrent, true)
})

test('rejects invalid release states without committing', async () => {
  for (const invalid of ['missing', 'draft', 'unpublished', 'mismatch', 'apk']) {
    const { state, run } = fixture()
    state.invalid = invalid
    const before = { ...state.files }
    await assert.rejects(run({}))
    assert.equal(state.commits.length, 0, invalid)
    assert.deepEqual(state.files, before, invalid)
  }
})

test('rejects malformed release tags without API calls', async () => {
  for (const tag of ['v1.0.0', 'android-v1.0', 'mobile-v1.0.0', 'android-v1.0.0-beta']) {
    const { state, run } = fixture()
    await assert.rejects(run({ tag }), /Invalid Android release tag/)
    assert.equal(state.releases.length, 0)
    assert.equal(state.commits.length, 0)
  }
})

test('retries from current main and preserves concurrent changes', async () => {
  const { state, run } = fixture()
  state.conflict = true
  await run({})
  assert.equal(state.commits.length, 2)
  assert.deepEqual(state.commits[0].parents, ['head-1'])
  assert.deepEqual(state.commits[1].parents, ['head-2'])
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(manifest.concurrent, true)
  assert.equal(manifest.android.tag, 'android-v1.0.1')
})
