// Copyright 2026 MTs0ra, GPL-3.0-or-later
plugins {
    id("com.android.asset-pack")
}

assetPack {
    packName.set("kokoro_pack")
    dynamicDelivery {
        deliveryType.set("install-time")
    }
}
