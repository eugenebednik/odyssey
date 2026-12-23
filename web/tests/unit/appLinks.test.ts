import { describe, expect, it } from 'vitest'
import { androidAssetLinks, appleAppSiteAssociation } from '../../server/utils/appLinks'

describe('the files that let the apps open share links', () => {
  it('claims only the trip and plan paths for the iPhone app', () => {
    expect(appleAppSiteAssociation('22NA7AQ45D.com.eugenebednik.odyssey')).toEqual({
      applinks: {
        details: [{
          appIDs: ['22NA7AQ45D.com.eugenebednik.odyssey'],
          components: [{ '/': '/t/*' }, { '/': '/p/*' }],
        }],
      },
    })
  })

  it('claims nothing when no app is configured, rather than an app with an empty id', () => {
    expect(appleAppSiteAssociation(' ')).toEqual({ applinks: { details: [] } })
    expect(androidAssetLinks('com.eugenebednik.odyssey', '')).toEqual([])
  })

  it('names the Android app by package and signing key, in the case Android compares', () => {
    expect(androidAssetLinks('com.eugenebednik.odyssey', 'aa:bb:cc, DD:EE:FF')).toEqual([{
      relation: ['delegate_permission/common.handle_all_urls'],
      target: {
        namespace: 'android_app',
        package_name: 'com.eugenebednik.odyssey',
        sha256_cert_fingerprints: ['AA:BB:CC', 'DD:EE:FF'],
      },
    }])
  })
})
