// Runs inside actions/github-script after Android Release publishes a release.
// Advances releases/latest-release.json on main with an atomic commit and retry.
function parseAndroidTag(tag) {
  if (typeof tag !== 'string') return null
  const match = /^android-v([0-9]+)\.([0-9]+)\.([0-9]+)$/.exec(tag)
  return match ? match.slice(1).map(component => BigInt(component)) : null
}

function compareVersions(a, b) {
  for (let index = 0; index < 3; index++) {
    if (a[index] !== b[index]) return a[index] > b[index] ? 1 : -1
  }
  return 0
}

module.exports = async function publishAndroidRelease({ github, context, tag }) {
  const version = parseAndroidTag(tag)
  if (!version) {
    throw new Error(`Invalid Android release tag: ${tag}`)
  }
  const { owner, repo } = context.repo
  const api = github.rest
  const manifestPath = 'releases/latest-release.json'

  for (let attempt = 0; attempt < 3; attempt++) {
    const { data: release } = await api.repos.getReleaseByTag({ owner, repo, tag })
    if (release.draft || !release.published_at || release.tag_name !== tag) {
      throw new Error(`Release is not published: ${tag}`)
    }
    if (!release.assets.some(asset => asset.state === 'uploaded' && asset.name.endsWith('.apk'))) {
      throw new Error(`Release has no uploaded APK: ${tag}`)
    }

    const { data: ref } = await api.git.getRef({ owner, repo, ref: 'heads/main' })
    const head = ref.object.sha
    const { data: file } = await api.repos.getContent({ owner, repo, path: manifestPath, ref: head })
    const manifest = JSON.parse(Buffer.from(file.content, 'base64').toString('utf8'))
    if (!manifest || typeof manifest !== 'object' || Array.isArray(manifest)) {
      throw new Error('Update manifest must be a JSON object')
    }
    const currentVersion = parseAndroidTag(manifest.android?.tag)
    if (currentVersion && compareVersions(version, currentVersion) <= 0) return

    manifest.android = { ...manifest.android, tag }
    const content = `${JSON.stringify(manifest, null, 2)}\n`
    const { data: blob } = await api.git.createBlob({
      owner, repo, content, encoding: 'utf-8',
    })
    const { data: parent } = await api.git.getCommit({ owner, repo, commit_sha: head })
    const { data: tree } = await api.git.createTree({
      owner, repo, base_tree: parent.tree.sha,
      tree: [{ path: manifestPath, mode: '100644', type: 'blob', sha: blob.sha }],
    })
    const { data: commit } = await api.git.createCommit({
      owner, repo, message: `chore(release): publish ${tag} update manifest`,
      tree: tree.sha, parents: [head],
    })
    try {
      await api.git.updateRef({ owner, repo, ref: 'heads/main', sha: commit.sha, force: false })
      return
    } catch (error) {
      if (attempt === 2 || ![409, 422].includes(error.status)) throw error
      const { data: current } = await api.git.getRef({ owner, repo, ref: 'heads/main' })
      if (current.object.sha === head) throw error
    }
  }
}
