/**
 * The two files that let the phone apps claim this site's share links, so a tapped /t/ or /p/
 * link opens Odyssey instead of the browser when it is installed. See "Links" in
 * docs/api-contract.md.
 *
 * Plain functions of their settings, so they can be tested without a server.
 */

/** The paths the apps open. Everything else on the site stays in the browser. */
export const APP_LINK_PATHS = ['/t/*', '/p/*'] as const

const list = (value: string): string[] =>
  value.split(',').map((item) => item.trim()).filter((item) => item !== '')

/** /.well-known/apple-app-site-association. `appIds` is "TEAMID.bundle.id", comma-separated. */
export function appleAppSiteAssociation(appIds: string): object {
  const ids = list(appIds)
  return {
    applinks: {
      details: ids.length === 0 ? [] : [{
        appIDs: ids,
        components: APP_LINK_PATHS.map((path) => ({ '/': path })),
      }],
    },
  }
}

/**
 * /.well-known/assetlinks.json. `fingerprints` are the SHA-256 of the keys that sign the app,
 * comma-separated: the Play signing key, and the upload key while testing a local build. None
 * set means an empty list, which Android reads as "this site claims no app".
 */
export function androidAssetLinks(packageName: string, fingerprints: string): object[] {
  const keys = list(fingerprints).map((key) => key.toUpperCase())
  if (packageName.trim() === '' || keys.length === 0) return []
  return [{
    relation: ['delegate_permission/common.handle_all_urls'],
    target: { namespace: 'android_app', package_name: packageName.trim(), sha256_cert_fingerprints: keys },
  }]
}
