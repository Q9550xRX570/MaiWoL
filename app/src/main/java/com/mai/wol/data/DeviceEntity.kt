package com.mai.wol.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val macAddress: String,
    val ipAddress: String = "",
    val localIp: String = "",
    val port: Int = 9,
    val tcpPort: Int = 0,
    val secureOnPassword: String? = null,
    val groupName: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    // Kapatma Parametreleri (Varsayılan Force Kapatma: shutdown /s /f /t 0)
    val shutdownType: String = "NONE",
    val shutdownPort: Int = 22,
    val shutdownUsername: String = "",
    val shutdownPassword: String = "",
    val shutdownCommand: String = "shutdown /s /f /t 0",
    val shutdownHttpUrl: String = "",
    // SSH kimlik doğrulama: "PASSWORD" veya "KEY"
    val sshAuthType: String = "PASSWORD",
    val sshPrivateKey: String = "",
    val sshKeyPassphrase: String = "",
    // İlk başarılı girişte kaydedilen SSH sunucu anahtarı (hex). Boşsa henüz öğrenilmedi.
    val sshHostKey: String = "",
    // LG webOS TV eşleşmesi: TV'nin verdiği anahtar ve sertifikasının SHA-256 özeti (hex)
    val tvClientKey: String = "",
    val tvCertificate: String = "",
    // Durum kontrolü: "AUTO", "TCP" veya "UDP". Seçimi StatusProtocols yapar. Port tcpPort alanındadır; UDP'de boşsa WoL portu kullanılır.
    val statusProtocol: String = "AUTO",
    // Dışarıdayken paketi evden gönderecek kayıtlı cihazın id'si. 0 ise kullanılmaz.
    val relayDeviceId: Long = 0,
    // Boşsa hazır betik çalışır. {mac} yerine MAC adresi yazılır.
    val relayCommand: String = "",
    // Uyku, yeniden başlatma gibi ek SSH komutları. Biçimi DeviceCommand belirler.
    val extraCommands: String = ""
)
