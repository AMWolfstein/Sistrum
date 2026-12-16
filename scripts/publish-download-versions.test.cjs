const { test } = require('node:test')
const assert = require('node:assert/strict')
const publish = require('./publish-download-versions.cjs')

function fixture() {
  const state = {
    files: {
      'public/static/config.json': JSON.stringify({ downloadVersion: '1.4.0', mobileDownloadVersion: '1.0.0', other: true }),
      'releases/latest-release.json': JSON.stringify({ android: { tag: 'mobile-v1.0.0' } }),
      'mobile/androidApp/build.gradle.kts': '    versionName = "2.0.0"\n',
    },
    head: 'head-1', commits: [], blobs: {}, tree: [], releases: [], conflict: false, invalid: null,
  }
  const github = { rest: {
    repos: {
      getContent: async ({ path, ref }) => {
        assert.equal(ref, state.head)
        return { data: { content: Buffer.from(state.files[path]).toString('base64') } }
      },
      getReleaseByTag: async ({ tag }) => {
        state.releases.push(tag)
        if (state.invalid === 'missing') throw Object.assign(new Error('Not found'), { status: 404 })
        return { data: { tag_name: tag, draft: state.invalid === 'draft', prerelease: state.invalid === 'prerelease',
          published_at: '2026-10-31', body: '## Fixes\n\n- Improve **playback** & pairing',
          assets: state.invalid === 'apk' ? [] : [{ name: 'app.apk', state: 'uploaded' }] } }
      },
    },
    git: {
      getRef: async ({ ref }) => {
        assert.equal(ref, 'heads/master')
        return { data: { object: { sha: state.head } } }
      },
      getCommit: async () => ({ data: { tree: { sha: 'base-tree' } } }),
      createBlob: async ({ content }) => {
        const sha = `blob-${Object.keys(state.blobs).length}`
        state.blobs[sha] = content
        return { data: { sha } }
      },
      createTree: async ({ tree }) => { state.tree = tree; return { data: { sha: 'new-tree' } } },
      createCommit: async args => { state.commits.push(args); return { data: { sha: 'new-commit' } } },
      updateRef: async ({ ref, force }) => {
        assert.equal(ref, 'heads/master')
        assert.equal(force, false)
        if (state.conflict) {
          state.conflict = false
          state.head = 'head-2'
          const config = JSON.parse(state.files['public/static/config.json'])
          config.other = 'concurrent change'
          state.files['public/static/config.json'] = JSON.stringify(config)
          throw Object.assign(new Error('Conflict'), { status: 422 })
        }
        for (const entry of state.tree) state.files[entry.path] = state.blobs[entry.sha]
      },
    },
  } }
  return { state, run: options => publish({ github, context: { repo: { owner: 'misa198', repo: 'airmedy' } }, ...options }) }
}

test('updates the Android download version and release manifest atomically', async () => {
  const { state, run } = fixture()
  await run({ mobile: true })
  assert.equal(state.commits.length, 1)
  assert.equal(state.tree.length, 2)
  const config = JSON.parse(state.files['public/static/config.json'])
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(config.downloadVersion, '1.4.0')
  assert.equal(config.mobileDownloadVersion, '2.0.0')
  assert.equal(manifest.android.tag, 'android-v2.0.0')
  assert.equal(config.other, true)
  assert.deepEqual(state.releases, ['android-v2.0.0'])
  await run({ mobile: true })
  assert.equal(state.commits.length, 1, 'unchanged values must not create a commit')
})

test('rejects publishing an Android v1 update', async () => {
  const { state, run } = fixture()
  state.files['mobile/androidApp/build.gradle.kts'] = '    versionName = "1.3.0"\n'
  await assert.rejects(run({ mobile: true }), /2\.0\.0 or later/)
  assert.deepEqual(state.releases, [])
  assert.equal(state.commits.length, 0)
})

for (const invalid of ['missing', 'draft', 'apk']) {
  test(`does not commit either file for invalid Android release: ${invalid}`, async () => {
    const { state, run } = fixture()
    state.invalid = invalid
    const before = { ...state.files }
    await assert.rejects(run({ mobile: true }))
    assert.equal(state.commits.length, 0)
    assert.deepEqual(state.files, before)
  })
}

test('accepts a published prerelease with an uploaded Android APK', async () => {
  const { state, run } = fixture()
  state.invalid = 'prerelease'
  await run({ mobile: true })
  assert.equal(state.commits.length, 1)
  const config = JSON.parse(state.files['public/static/config.json'])
  const manifest = JSON.parse(state.files['releases/latest-release.json'])
  assert.equal(config.mobileDownloadVersion, '2.0.0')
  assert.equal(manifest.android.tag, 'android-v2.0.0')
  assert.deepEqual(state.releases, ['android-v2.0.0'])
})

test('retries from current HEAD and preserves concurrent changes', async () => {
  const { state, run } = fixture()
  state.conflict = true
  await run({ mobile: true })
  assert.equal(state.commits.length, 2)
  assert.deepEqual(state.commits[1].parents, ['head-2'])
  assert.equal(JSON.parse(state.files['public/static/config.json']).other, 'concurrent change')
  assert.equal(JSON.parse(state.files['releases/latest-release.json']).android.tag, 'android-v2.0.0')
})

test('requires the mobile publication channel', async () => {
  const { run } = fixture()
  await assert.rejects(run({}), /Select mobile/)
})
