# CHANGELOG

<!-- version list -->

## v1.5.1 (2026-12-15)

### Bug Fixes

- **deps**: Bump keycloak to 26.8.3-0
  ([`14e3b8f`](https://github.com/OCR4all/LAREX/commit/14e3b8f9af83b95d49392f2f95fb1540c6dee498))


## v1.5.0 (2026-12-14)

### Bug Fixes

- **actions**: Keep workspace Actions in a stable name order
  ([`d3de62e`](https://github.com/OCR4all/LAREX/commit/d3de62e952fae1920ef947b1e02770d5d25bc1b7))

- **api**: Report rejected requests with their real status and message
  ([`34657aa`](https://github.com/OCR4all/LAREX/commit/34657aa190496b5006fdb1d81e6ee5718688a5fc))

- **dictionaries**: Show entries when opening a dictionary without a reload
  ([`9a7676a`](https://github.com/OCR4all/LAREX/commit/9a7676a91ac6174d929b8e9ff66ac3f558d6a3bc))

- **editor**: Keep textline display filters across page changes
  ([`36832bc`](https://github.com/OCR4all/LAREX/commit/36832bce2be4db051e0f948ef2c6c75d4fe19327))

- **editor**: Pass undefined instead of null to status pill title
  ([`245e875`](https://github.com/OCR4all/LAREX/commit/245e875d34857dbe656ab9f2486ae5a3efebc65a))

- **editor**: Truncate status pill messages instead of wrapping
  ([`8e2b5ee`](https://github.com/OCR4all/LAREX/commit/8e2b5ee6607ca4ff3e867cb0bdb54db01c4fbfd1))

- **projects**: Size the page description column by viewport width
  ([`bee3512`](https://github.com/OCR4all/LAREX/commit/bee3512923948fd16cebd231aac169d100db6b3a))

- **validation**: Move @Valid onto list element types
  ([`0d2b15f`](https://github.com/OCR4all/LAREX/commit/0d2b15f42573fa92eae176f321d9c04b2925b0f7))

### Code Style

- **table**: Highlight hovered rows with rounded ends
  ([`1138d19`](https://github.com/OCR4all/LAREX/commit/1138d192e177be53427fcba62ebef89987f0155b))

### Continuous Integration

- **release**: Allow forcing the next release candidate
  ([`3a7afb7`](https://github.com/OCR4all/LAREX/commit/3a7afb779868585bec6e5f51ed5337f12f7e1724))

- **release**: Rebuild image runtime stages so OS security updates are current
  ([`69c982d`](https://github.com/OCR4all/LAREX/commit/69c982dff281c999361b59e5dcafbeb7d5fe6efa))

### Documentation

- **actions**: List page preprocessing action
  ([`70ef8ef`](https://github.com/OCR4all/LAREX/commit/70ef8ef4c31ba9b6dfa809a9cb68a72c05ab9942))

### Features

- **actions**: Add selected Actions in one batch request
  ([`6951d5d`](https://github.com/OCR4all/LAREX/commit/6951d5d9646ed7738accb84a50846637473b80c6))

- **actions**: Run an Action on all pages of several selected projects
  ([`e9354ef`](https://github.com/OCR4all/LAREX/commit/e9354ef49d9c8a3361d76a085a5d1841d20af75d))

- **actions**: Select or deselect all Actions in the add modal
  ([`fc8517b`](https://github.com/OCR4all/LAREX/commit/fc8517ba04d5ec628ef58665cbae5f2f5d4d83dd))

- **editor**: Hide unusable tools in the compact toolbar
  ([`41b3662`](https://github.com/OCR4all/LAREX/commit/41b3662b1c4a3b3645cf2b9cf23a7106920d70dc))

- **editor**: Stop at the browser's canvas limit instead of losing open pages
  ([`3f4ea87`](https://github.com/OCR4all/LAREX/commit/3f4ea8725b850d9e5611ecea7454dfbc1f195529))

- **export**: Allow exporting PAGE XML without images
  ([`4230533`](https://github.com/OCR4all/LAREX/commit/4230533dbcba8dbcc2098b094c0b2a9b1a3afa28))

- **export**: Export ground truth only and warn about lines without it
  ([`baf760e`](https://github.com/OCR4all/LAREX/commit/baf760eef6f67f4c15c077ab989532c0fd8ccc56))

- **iiif**: Download all linked images of a project as a job
  ([`a4326d1`](https://github.com/OCR4all/LAREX/commit/a4326d1a4326f7b70cc41018dbf723b2133e83d9))

- **iiif**: Link images at their source and import linked annotations
  ([`79364c6`](https://github.com/OCR4all/LAREX/commit/79364c6667eb4c6e435097439754b37a2d47c376))

- **jobs**: Show indeterminate progress while uploads process on the server
  ([`60f3a84`](https://github.com/OCR4all/LAREX/commit/60f3a8470844b2775ec046153d72a2ab245a343d))

- **projects**: Add project-wide actions to the overview row menu
  ([`42b4066`](https://github.com/OCR4all/LAREX/commit/42b40667789c7eeccec73858abb322c15da22dde))

- **projects**: Import confirmed project packages as background jobs
  ([`d0bc890`](https://github.com/OCR4all/LAREX/commit/d0bc89055d97392bffcc9f08de14db39a6fefc03))

- **projects**: Select page ranges with shift-click
  ([`802cf8f`](https://github.com/OCR4all/LAREX/commit/802cf8fdee659ff24612bbb23e7b40d5bfe5617f))

- **projects**: Truncate long page descriptions with a tooltip
  ([`6960fcf`](https://github.com/OCR4all/LAREX/commit/6960fcf3ccbed8ae974a6e1f749e18ac7ff9de4c))

- **search**: Open results in new tabs and show comment hits as quotes
  ([`6a114fb`](https://github.com/OCR4all/LAREX/commit/6a114fbf19909dec1c2c63cd2eaf44e91562a5aa))

- **search**: Search all text indices with shared page filters and open hits in the editor
  ([`3f0e5f8`](https://github.com/OCR4all/LAREX/commit/3f0e5f8542312554756064c793fcee8324cbb5d7))

- **status**: Show the job's project in the status center
  ([`e8ca9c0`](https://github.com/OCR4all/LAREX/commit/e8ca9c0ecc44a62ffce6432b56514fc80c513166))

- **ui**: Add keyboard shortcuts to dialog and slideover actions
  ([`ed8a1c7`](https://github.com/OCR4all/LAREX/commit/ed8a1c7c7b8d975951d4a0e73ae3594a98d6762e))

- **upload**: Accept HEIC/HEIF images and convert them to JPEG
  ([`afac106`](https://github.com/OCR4all/LAREX/commit/afac106dfc7dd33e898ef0e777b337ec3c4e51bb))

- **uploads**: Accept multi-GB project packages
  ([`9bd09ac`](https://github.com/OCR4all/LAREX/commit/9bd09ac55072267dee7a2a7a65082157050d68c1))

### Performance Improvements

- **dictionaries**: Bulk insert imported entries
  ([`59fd1ba`](https://github.com/OCR4all/LAREX/commit/59fd1ba15e79878e2cbc74b1667364a538c2c23d))

- **editor**: Mipmap the page image texture to stop shimmer on zoom and pan
  ([`b94a167`](https://github.com/OCR4all/LAREX/commit/b94a167b1c416e3db4f610815abe73ea0747b8cb))

### Refactoring

- **actions**: Bootstrap only mock processors in dev
  ([`8c50c7c`](https://github.com/OCR4all/LAREX/commit/8c50c7c22c16707f67c9a921cee3936c9cafdd47))

- **project**: Replace duplicate page table filters with the page filter button
  ([`4c0bf5a`](https://github.com/OCR4all/LAREX/commit/4c0bf5a6f760423bdbade15e8e67afbcb95363e4))


## v1.4.1 (2026-12-02)

### Bug Fixes

- **editor**: Limit select all to selectable elements and keep the selection after deleting children
  ([`260e407`](https://github.com/OCR4all/LAREX/commit/260e407c96579a6fd4dd680d02984ae5b89beaaf))

### Build System

- **backend**: Cache gradle dependencies in a separate image layer
  ([`e5ea638`](https://github.com/OCR4all/LAREX/commit/e5ea6385e7e04edc7af2828f7138c2e38fefa87d))

### Chores

- **backend**: Bump page4j to 1.2.0
  ([`cc5ffe9`](https://github.com/OCR4all/LAREX/commit/cc5ffe9d6a6c518784442bfd978e394332cbc5c1))

- **dependencies**: Bump spring boot to 4.2.0
  ([`f1d1e85`](https://github.com/OCR4all/LAREX/commit/f1d1e85b9a55e6e154281951d7d97bda6a3af12f))

### Continuous Integration

- Build images in parallel and retag images whose inputs are unchanged
  ([`66e55ec`](https://github.com/OCR4all/LAREX/commit/66e55ecf1def5e3827950b7b2136f529dd7c98a4))

- Cache image builds in ghcr and drop the unused postgres service
  ([`e7530c6`](https://github.com/OCR4all/LAREX/commit/e7530c630306a6b3365659cfc21747496b15b48b))

- Delete branch images older than 30 days weekly
  ([`79a9361`](https://github.com/OCR4all/LAREX/commit/79a93611a84bbc620d7491959f1440484889fe91))

- Parallelize frontend checks, skip duplicate builds and add job timeouts
  ([`f14c555`](https://github.com/OCR4all/LAREX/commit/f14c55563e3763e0b1d6cede7bb4e816735bfb47))

- Replace dependabot with renovate
  ([`c0b190d`](https://github.com/OCR4all/LAREX/commit/c0b190d46676188107c574c9dd93effcb91feb5f))

### Documentation

- **actions**: Remove the pagexml ner action
  ([`396ed8a`](https://github.com/OCR4all/LAREX/commit/396ed8ac84a0f56518d972c5710daef5b501f79f))

### Testing

- **backend**: Share one postgres container per test fork and run two forks
  ([`e61b870`](https://github.com/OCR4all/LAREX/commit/e61b87081a0755d0ffbd2fa53660983a328a76a9))


## v1.4.0 (2026-11-25)

### Bug Fixes

- **editor**: Select the smallest of overlapping regions at the same level
  ([`8947e7a`](https://github.com/OCR4all/LAREX/commit/8947e7a80d0f2e8f758affb299a7f568b7af987f))

### Chores

- **deps**: Bump larex-action-kraken to 0.7.0
  ([`1be91ed`](https://github.com/OCR4all/LAREX/commit/1be91edd43284e3966ef4e50b5a1a82270a85782))

### Features

- **editor**: Add link and join icons to relation labels
  ([`6b5c773`](https://github.com/OCR4all/LAREX/commit/6b5c77387c6231567e975063522e85594942780d))

- **editor**: Move regions between parents in the structure tree and context menu
  ([`4305abf`](https://github.com/OCR4all/LAREX/commit/4305abf56cc1a278962917aec0fe04a5314002f6))

- **editor**: Show the relations overlay when opening the relations panel
  ([`d548c83`](https://github.com/OCR4all/LAREX/commit/d548c83295923962a99fdca754502ea163a8acb3))

### Testing

- **e2e**: Wait for the previous context menu to close before opening the next
  ([`d043b10`](https://github.com/OCR4all/LAREX/commit/d043b10e802954bed0d08607fbd8007b7b7285a9))


## v1.3.0 (2026-11-24)

### Bug Fixes

- **backend**: Keep files of locked pages unchanged in uploads, server imports and normalization
  ([`ff36a99`](https://github.com/OCR4all/LAREX/commit/ff36a9942914678f74db73569d71a1160ec7b4e5))

- **backend**: Keep IIIF images of locked pages unchanged in IIIF imports
  ([`dd3b51f`](https://github.com/OCR4all/LAREX/commit/dd3b51fc6bb110c4313fbdee13c14810a0d39c6c))

- **backend**: Keep the review permission of global admins in upload workers
  ([`ce446a8`](https://github.com/OCR4all/LAREX/commit/ce446a873a07d4cb978c0d71199ed9d561616716))

- **backend**: Require workspace and project access for upload conflicts
  ([`88aafbc`](https://github.com/OCR4all/LAREX/commit/88aafbc03a6f20c03da203b5090f1f2fe6772636))

- **editor**: Show the restore confirmation above the version comparison
  ([`4941309`](https://github.com/OCR4all/LAREX/commit/49413090757f66c37a0e5451edd9f9d66a5605e9))

- **frontend**: Import table cell components so page sort buttons render
  ([`237f7d6`](https://github.com/OCR4all/LAREX/commit/237f7d6eba473cd6d6d17fde2e7d79980e4d3b72))

- **import**: Cover more Transkribus PAGE XML deviations
  ([`0c878d4`](https://github.com/OCR4all/LAREX/commit/0c878d46ab7f2af0b0647ecc8052d12ee95a7986))

### Build System

- **frontend**: Pre-bundle codemirror commands, vue-flow and prettier
  ([`717a1ba`](https://github.com/OCR4all/LAREX/commit/717a1ba7434ececd3ea260bd3e453b869d386696))

### Documentation

- Correct outdated instructions and remove stale content
  ([`65a7e03`](https://github.com/OCR4all/LAREX/commit/65a7e039a031153fe638221bce9886d9f65f56fc))

- **actions**: Describe the download retry window of the SDK
  ([`ba527f0`](https://github.com/OCR4all/LAREX/commit/ba527f0403326dcd2375359db94c0e5d9a43c52c))

- **actions**: List available official and community Actions
  ([`a10144d`](https://github.com/OCR4all/LAREX/commit/a10144dd4884b681c5d88427c6fa4efe53ecc71c))

### Features

- **editor**: Add export, dataset and copy actions for the active page
  ([`c207d2d`](https://github.com/OCR4all/LAREX/commit/c207d2d2fec93a6fc8146c818c700a9303dcd2fb))


## v1.2.0 (2026-11-23)

### Chores

- Fix keycloak theme deps
  ([`2951962`](https://github.com/OCR4all/LAREX/commit/29519621fe56d65a14cf92633fbe4eae8d783e74))

- Update dependencies
  ([`ce18839`](https://github.com/OCR4all/LAREX/commit/ce18839dce43cf99ccfba1b49c52755930520886))

- **frontend**: Bump nuxt test-utils setup version
  ([`109eb94`](https://github.com/OCR4all/LAREX/commit/109eb9412be5d943cc1dcbb88b9fe69f21a55583))

### Continuous Integration

- Target dev branch for dependabot updates
  ([`1f73bf6`](https://github.com/OCR4all/LAREX/commit/1f73bf648c8fc2c76ab47c064702bdcec9b8fdd5))

- **deps**: Target dev, add cooldown and limit dependabot to direct deps
  ([`bd49aae`](https://github.com/OCR4all/LAREX/commit/bd49aaec6601a3cbdc0c7d0e315f7a4120bb25c5))

### Features

- **frontend**: Replace delete confirmations with undo toasts
  ([`b690430`](https://github.com/OCR4all/LAREX/commit/b6904303d7d22a70f08090bd5c18b0198c89106e))

- **import**: Normalize Transkribus PAGE XML exports on import
  ([`194879a`](https://github.com/OCR4all/LAREX/commit/194879a541c0e143d83d9428662d7c7c325173d1))

- **workspace**: Edit settings inline and allow an undefined GT index
  ([`6e4160d`](https://github.com/OCR4all/LAREX/commit/6e4160d017810935551471122e9492acbf5d1adf))

### Testing

- **db**: Replay upgrade seeds from 1.0.0 and check released migrations in CI
  ([`2491368`](https://github.com/OCR4all/LAREX/commit/24913683c66b4fe2a155519ddb4c82fa96000c6d))


## v1.1.1 (2026-11-23)

### Bug Fixes

- **upload**: Keep uploaded temp files unchanged when converting XML so finalize cannot fail the
  session
  ([`e0ff96b`](https://github.com/OCR4all/LAREX/commit/e0ff96b3d5482f24cd8f291f6598e673a4bd73f2))


## v1.1.0 (2026-11-23)

### Bug Fixes

- **datasets**: Keep linked items, task links and search lexicon in sync with source pages and
  projects
  ([`fe9f404`](https://github.com/OCR4all/LAREX/commit/fe9f404bdd679a39fad29a7f48f9da4d6e1384d0))

- **docs**: Add specific host for devServer
  ([`deec7a0`](https://github.com/OCR4all/LAREX/commit/deec7a0c5647344c670944cb8980086136e327c1))

- **editor**: Let entity ID use available status bar width before truncating
  ([`840c5e4`](https://github.com/OCR4all/LAREX/commit/840c5e40e086dda5d101c98c3b61c44f692a8346))

- **keycloak**: Animate dither shader by writing uniforms through the material
  ([`3b1f1c0`](https://github.com/OCR4all/LAREX/commit/3b1f1c01d582d4a1fdc4ecfdbdb18945ea91f19f))

### Build System

- **compose**: Wait for healthy backend and keycloak before starting the dev frontend
  ([`7da357d`](https://github.com/OCR4all/LAREX/commit/7da357dabcd3f7f92f302dc9e9a591516f9500e8))

- **keycloak**: Drop unused dependencies and upgrade to React 19, Vite 8 and Storybook 10
  ([`c52027d`](https://github.com/OCR4all/LAREX/commit/c52027d37b0628fd46ce338523a85c52e6d0009d))

### Chores

- **config**: Bump theme version
  ([`ddd9721`](https://github.com/OCR4all/LAREX/commit/ddd9721ee8d55c2e2efd5776be24bb5b46d14433))

### Continuous Integration

- **keycloak**: Pin bahmutov/npm-install to v1.12.1
  ([`28510f2`](https://github.com/OCR4all/LAREX/commit/28510f229927bcd01781000316696c958c5eaa61))

- **release**: Publish release candidates from dev and retire the next and staging branches
  ([`30e11db`](https://github.com/OCR4all/LAREX/commit/30e11db89c460f95b831f66c7949f1c9bbfabad7))

- **release**: Stamp release versions into the committed theme metadata
  ([`edb0437`](https://github.com/OCR4all/LAREX/commit/edb04373a24651ca41b8520eae866091878acedc))

### Documentation

- Streamline wording
  ([`7658bda`](https://github.com/OCR4all/LAREX/commit/7658bda6126af7a022bb499ae38dfde613ed11df))

### Features

- **annotations**: Record PAGE XML authors and make attribution configurable per workspace
  ([`b4c7cee`](https://github.com/OCR4all/LAREX/commit/b4c7ceed3067718f3848cac874bcb0ce9e337160))

- **editor**: Flag and reveal textline text hidden by index filters
  ([`a31495d`](https://github.com/OCR4all/LAREX/commit/a31495d92502fa46182349b2b55b02ccd3f9c4b6))

- **import**: Import and export FineReader XML and hOCR
  ([`cfda571`](https://github.com/OCR4all/LAREX/commit/cfda571ae48233f9861b0098560d90701dff8ede))

- **import**: Scale physical-unit ALTO to the page image and accept ALTO in all imports
  ([`d7a9642`](https://github.com/OCR4all/LAREX/commit/d7a964231de251adcd8c7720c6d2a69e362d8be7))

- **upload**: Import ALTO by converting it to PAGE XML
  ([`1eb3bf2`](https://github.com/OCR4all/LAREX/commit/1eb3bf2b5261283c34e62ea1b78f624e859539c2))

### Performance Improvements

- **deploy**: Gzip JSON and XML responses in the bundled nginx
  ([`9447e16`](https://github.com/OCR4all/LAREX/commit/9447e1658e94d511cc33986c3bff9e8b448de603))

- **pages**: Load project page lists read-only with tags in one query
  ([`741b38a`](https://github.com/OCR4all/LAREX/commit/741b38a686c48c69d822317e146e5636ff3bc1e8))

- **search**: Skip unused project groups and plan each query for its search term
  ([`8eaeb2a`](https://github.com/OCR4all/LAREX/commit/8eaeb2a269a7e330089a932dbfa223ab326c5146))

### Refactoring

- **keycloak**: Remove unused form and separator components
  ([`a1e4a17`](https://github.com/OCR4all/LAREX/commit/a1e4a17ad2f25ce7864ca79e56c0f98eb9d6a133))

### Testing

- **backend**: Verify upgrades from a seeded 1.0.0 database
  ([`e2b769f`](https://github.com/OCR4all/LAREX/commit/e2b769faeea8d5fcf651f22c9560b4fd7747c15b))


## v1.0.0 (2026-11-20)

- Initial Release
