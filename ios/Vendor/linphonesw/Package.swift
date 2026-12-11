// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "linphonesw",
    platforms: [
        .iOS(.v13)
    ],
    products: [
        .library(
            name: "linphonesw",
            targets: ["linphonesw"]
        )
    ],
    targets: [
        
			.binaryTarget(
				name: "bctoolbox-ios",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/bctoolbox-ios.xcframework.zip",
				checksum: "011009f31988e222c8c124cea90130253445c005f09b6b8b02d5b817b26dd1ca"
			),
			
			.binaryTarget(
				name: "bctoolbox-tester",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/bctoolbox-tester.xcframework.zip",
				checksum: "4dbf4a9afd67a49326c49b91563b8974baf0470ffff5b37a137728e5195c4fbe"
			),
			
			.binaryTarget(
				name: "bctoolbox",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/bctoolbox.xcframework.zip",
				checksum: "f93c312545695a79fe15e064de8d6ba141fd6535d0b7166f6761b769f6bf7eb7"
			),
			
			.binaryTarget(
				name: "belcard",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/belcard.xcframework.zip",
				checksum: "07479a3902da2afabdad233f1655ef7db7fc7dbc346e7e359cfdcca7d0169f03"
			),
			
			.binaryTarget(
				name: "belle-sip",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/belle-sip.xcframework.zip",
				checksum: "8bfd218ce3fb3d14bf059ebc4d0754a5c0dedc36eef97d949db13a1508bb01a2"
			),
			
			.binaryTarget(
				name: "belr",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/belr.xcframework.zip",
				checksum: "90da8083acfb03acd3315ae15dff6894315b6360a1f6b9d7b2daca7194876799"
			),
			
			.binaryTarget(
				name: "lime",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/lime.xcframework.zip",
				checksum: "fe36296fa63572d1d4aba00197d9c45ba60758cdc9f2512655e4713a6b8178f9"
			),
			
			.binaryTarget(
				name: "linphone",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/linphone.xcframework.zip",
				checksum: "da9571d571d791685193d551955f930884b4ff1748c2b4cc1476e0e6024e48af"
			),
			
			.binaryTarget(
				name: "linphonetester",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/linphonetester.xcframework.zip",
				checksum: "f3c0617b3d2f1b813909d421913fcb5b9805c1b91acd634eee8c6eb624432536"
			),
			
			.binaryTarget(
				name: "mbedcrypto",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/mbedcrypto.xcframework.zip",
				checksum: "0b0b7180ea7fbc27ffaa191ad5e0e40bff5d953b0f3eedb5ffbe42b63b99ddb8"
			),
			
			.binaryTarget(
				name: "mbedtls",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/mbedtls.xcframework.zip",
				checksum: "425150671a84c176f88a7636a48ad67baa2ec51d1e431c4b2d522c44b3d07d70"
			),
			
			.binaryTarget(
				name: "mbedx509",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/mbedx509.xcframework.zip",
				checksum: "6544f118b4d2d4d2b27766f680aa47b7794cd8f1e2b5eef5e9a60e16ea2889a2"
			),
			
			.binaryTarget(
				name: "mediastreamer2",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/mediastreamer2.xcframework.zip",
				checksum: "459bcc2f0e1ca460abfb310e6889e391388276938eb0b50855ae2219e5c758de"
			),
			
			.binaryTarget(
				name: "msamr",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/msamr.xcframework.zip",
				checksum: "9e6df03f6de3bd7ae53f8120aa3f44a9986ffcb84f9b6154a3a9da4cc9c1fd3d"
			),
			
			.binaryTarget(
				name: "mscodec2",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/mscodec2.xcframework.zip",
				checksum: "6f0909855673e9e3a40efa2eb383397f1f32dfdc04e009f9daf933c8c54534fe"
			),
			
			.binaryTarget(
				name: "msopenh264",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/msopenh264.xcframework.zip",
				checksum: "e334d7800e3852a7a3263206dc5d0ed8ca59a941d46ca234bcc32c21b181b8c8"
			),
			
			.binaryTarget(
				name: "ortp",
				url: "https://download.linphone.org/releases/ios//spm//linphone-sdk-swift-ios-5.5.47/XCFrameworks/ortp.xcframework.zip",
				checksum: "9102ab7d4c7f03188b43bd3ca16f2ea323321f9932b60f83af8b6b6b306780e2"
			),
			
		.target(
			name: "linphonexcframeworks",
			dependencies: ["bctoolbox-ios", "bctoolbox-tester", "bctoolbox", "belcard", "belle-sip", "belr", "lime", "linphone", "linphonetester", "mbedcrypto", "mbedtls", "mbedx509", "mediastreamer2", "msamr", "mscodec2", "msopenh264", "ortp"]
		),

		.target(
			name: "linphonesw",
			dependencies: ["linphonexcframeworks"]
		)
    ]
)

