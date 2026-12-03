// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from Coda v0.1.4, Features/Pages/DisclaimerView.swift.
package org.feoearth.coda

internal object Disclaimer {
    // Increase when the terms change in substance so existing users see the revised text.
    const val VERSION = 3
    const val ACCEPTED_VERSION_KEY = "disclaimer.acceptedVersion"

    data class Clause(val title: String, val body: String)

    const val SUMMARY = "使用 Coda 前，请仔细阅读以下条款。点按“同意并继续”即表示你已阅读、理解并接受全部内容。"

    val clauses = listOf(
        Clause("软件性质", "Coda 是开源的非官方第三方音乐客户端，与网易云音乐、QQ 音乐、酷狗音乐、汽水音乐、波点音乐及其关联公司均无隶属、合作、授权或背书关系。上述名称与商标归各自权利人所有，仅用于说明兼容的服务。"),
        Clause("内容与版权", "Coda 项目不托管或分发音频。歌曲、歌词、封面、评论等由相应服务提供，版权归原权利人所有。你可以主动将有权上传的本地音频上传至自己的网易云音乐云盘。请支持正版音乐，通过平台会员获取相应权益。"),
        Clause("第三方音源", "启用跨平台回退后，当前平台无法播放某首歌时，Coda 会从其他音乐平台匹配同一首歌，并按需使用你在相应平台保存的账号。你也可以自行导入第三方音源脚本。Coda 不内置、不提供也不推荐任何第三方音源，导入的脚本及其访问的服务不由 Coda 控制，其可用性、准确性与合法性均无法保证，由你自行选择并承担责任。请遵守所在地法律法规。"),
        Clause("账号风险", "Coda 通过非官方接口访问平台服务，可能不符合相关平台的用户协议。由此可能导致登录失效、功能受限，甚至账号被限制或封禁，相关风险由你自行承担。请勿用于批量、自动化或其他异常访问。"),
        Clause("数据与隐私", "Coda 不设自有服务器，不收集个人信息或使用数据。登录凭证使用 Android Keystore 中的密钥加密后保存在本机，仅用于向对应平台发送请求。导入的登录数据含有账号凭证，请勿与他人分享。打开设置中的仓库、问题反馈或版本发布链接会访问 GitHub。"),
        Clause("下载与缓存", "下载和缓存的内容仅供你在本机离线收听，不得传播、分享或用于商业用途。会员到期或版权变更后，请删除相应内容。"),
        Clause("用途与许可", "本项目以个人学习、研究与交流为目的开发。请勿将本软件用于违反法律法规或侵犯他人合法权益的用途。通过本软件获取的音频、歌词、封面等内容不得用于商业用途或二次传播。本软件以 GNU AGPL v3.0 许可证发布，使用、修改与分发须遵守该许可证。"),
        Clause("无担保与责任限制", "本软件按“现状”提供，不保证持续可用、没有错误或适合特定用途。在法律允许的范围内，开发者不对因使用或无法使用本软件造成的任何直接或间接损失承担责任，包括但不限于账号封禁、数据丢失或设备问题。"),
        Clause("权利通知", "如果你认为本项目侵犯了你的合法权益，请通过 GitHub Issues 联系开发者，核实后将及时处理。"),
        Clause("条款变更", "本声明可能随版本更新而修订，修订后会再次请求你确认。如不同意本声明的任何内容，请停止使用并删除本软件。"),
    )
}
