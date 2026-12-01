package com.sygzcd.seckillmall.config;

import com.alipay.api.AlipayClient;
import com.alipay.api.CertAlipayRequest;
import com.alipay.api.DefaultAlipayClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

/**
 * 支付宝沙箱客户端配置（证书模式）
 *
 * 关键点：
 * 1. 当面付属于资金类接口，官方要求「证书模式」加签，公钥模式会报 isv.invalid-signature
 * 2. 证书模式下 SDK 会在请求中自动携带 app_cert_sn 与 alipay_root_cert_sn
 * 3. 调用方必须用 certificateExecute()，不能再用 execute()（SDK 会直接抛异常）
 * 4. 支付宝根证书为国密 SM2 曲线，依赖 BouncyCastle 才能解析
 * 5. APPID 与私钥从环境变量/.env 注入，三份证书放在 classpath 的 certs/ 目录
 */
@Slf4j
@Configuration
public class AlipayConfig {

    @Value("${alipay.app-id:}")
    private String appId;

    @Value("${alipay.private-key:}")
    private String privateKey;

    @Value("${alipay.app-cert-path:}")
    private String appCertPath;

    @Value("${alipay.alipay-public-cert-path:}")
    private String alipayPublicCertPath;

    @Value("${alipay.root-cert-path:}")
    private String rootCertPath;

    @Value("${alipay.gateway:}")
    private String gateway;

    @Value("${alipay.notify-url:}")
    private String notifyUrl;

    /** 密钥与证书是否齐全。未配置时支付接口给出明确提示，而不是抛一堆 SDK 底层异常。 */
    public boolean isConfigured() {
        return StringUtils.hasText(appId) && StringUtils.hasText(privateKey)
                && StringUtils.hasText(appCertPath)
                && StringUtils.hasText(alipayPublicCertPath)
                && StringUtils.hasText(rootCertPath);
    }

    public String getNotifyUrl() {
        return notifyUrl;
    }

    /**
     * 从支付宝公钥证书中提取 RSA 公钥（Base64/X509 编码），供异步通知验签使用。
     * 证书模式不再配置公钥字符串，验签公钥只认证书这一份。
     */
    public String getAlipayPublicKeyFromCert() {
        try (InputStream in = new ClassPathResource(alipayPublicCertPath).getInputStream()) {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            X509Certificate cert = (X509Certificate) factory.generateCertificate(in);
            return Base64.getEncoder().encodeToString(cert.getPublicKey().getEncoded());
        } catch (Exception e) {
            log.error("读取支付宝公钥证书失败: {}", alipayPublicCertPath, e);
            return null;
        }
    }

    @Bean
    public AlipayClient alipayClient() {
        if (!isConfigured()) {
            log.warn("支付宝沙箱密钥或证书未配置（ALIPAY_APP_ID / ALIPAY_PRIVATE_KEY / certs/），支付功能不可用，其余功能正常");
            return new DefaultAlipayClient(gateway, "NOT_CONFIGURED", "NOT_CONFIGURED",
                    "json", "UTF-8", "NOT_CONFIGURED", "RSA2");
        }
        try {
            CertAlipayRequest request = new CertAlipayRequest();
            request.setServerUrl(gateway);
            request.setAppId(appId);
            request.setPrivateKey(privateKey);
            request.setFormat("json");
            request.setCharset("UTF-8");
            request.setSignType("RSA2");
            request.setCertPath(resolvePath(appCertPath));
            request.setAlipayPublicCertPath(resolvePath(alipayPublicCertPath));
            request.setRootCertPath(resolvePath(rootCertPath));
            return new DefaultAlipayClient(request);
        } catch (Exception e) {
            throw new IllegalStateException("支付宝证书模式客户端初始化失败", e);
        }
    }

    /**
     * 证书路径按优先级兼容三种写法：
     * - 本机绝对路径（如 D:/Downloads/xxx.crt）
     * - 相对工作目录（默认 certs/xxx.crt，mvnw spring-boot:run 的工作目录即项目根）
     * - classpath 资源（证书若打包进 src/main/resources/certs/ 也能用）
     */
    private String resolvePath(String path) throws Exception {
        if (path.startsWith("/") || path.matches("^[A-Za-z]:[\\\\/].*")) {
            return path;
        }
        java.io.File file = new java.io.File(path);
        if (file.exists()) {
            return file.getAbsolutePath();
        }
        ClassPathResource resource = new ClassPathResource(path);
        return resource.getFile().getAbsolutePath();
    }
}
