(function initI18n(globalScope) {
  const I18N_DICT = {
    en: {
      nav_copilot: "AI Copilot",
      nav_overview: "Overview",
      nav_analytics: "Analytics",
      nav_transactions: "Transactions",
      nav_chat: "Transaction Chat",
      nav_growth_desk: "Growth Desk",
      nav_demo_gallery: "Explore Demo Datasets",
      workspace_note: "Consent-controlled workspace",
      page_title_copilot: "AI Retention Copilot",
      consent_heading: "Merchant Data Consent",
      upload_heading: "Upload Merchant Transactions",
      payment_mix_heading: "Payment Mix & Provider Share",
      opportunity_heading: "Commercial Opportunity Priority",
      mdr_heading: "MDR Commercial Scenario Simulator",
      weekly_heading: "Weekly Business Review",
      analyze_btn: "Analyze Business & Recommend",
      load_demo_btn: "Load Scenario Data",
      export_pdf_btn: "Download analysis PDF",
      simulate_mdr_btn: "Simulate MDR Scenario",
    },
    hi: {
      nav_copilot: "AI कोपायलट (Copilot)",
      nav_overview: "अवलोकन (Overview)",
      nav_analytics: "विश्लेषण (Analytics)",
      nav_transactions: "लेन-देन (Transactions)",
      nav_chat: "लेन-देन चैट (Chat)",
      nav_growth_desk: "ग्रोथ डेस्क (Growth Desk)",
      nav_demo_gallery: "डेमो डेटासेट (Demo Datasets)",
      workspace_note: "सहमति-नियंत्रित कार्यक्षेत्र (Consent-controlled)",
      page_title_copilot: "AI मर्चेंट ग्रोथ कोपायलट",
      consent_heading: "मर्चेंट डेटा सहमति (DPDP Consent)",
      upload_heading: "मर्चेंट लेन-देन अपलोड करें (Upload)",
      payment_mix_heading: "पेमेंट मिक्स और प्रोवाइडर शेयर (Payment Mix)",
      opportunity_heading: "व्यावसायिक अवसर प्राथमिकता (Opportunity Priority)",
      mdr_heading: "MDR परिदृश्य सिम्युलेटर (MDR Simulator)",
      weekly_heading: "साप्ताहिक व्यवसाय समीक्षा (Weekly Review)",
      analyze_btn: "विश्लेषण चलाएं (Analyze)",
      load_demo_btn: "डेमो डेटा लोड करें",
      export_pdf_btn: "विश्लेषण PDF डाउनलोड करें",
      simulate_mdr_btn: "MDR सिम्युलेट करें",
    },
    kn: {
      nav_copilot: "AI ಕೋಪೈಲಟ್ (Copilot)",
      nav_overview: "ಅವಲೋಕನ (Overview)",
      nav_analytics: "ವಿಶ್ಲೇಷಣೆ (Analytics)",
      nav_transactions: "ವಹಿವಾಟುಗಳು (Transactions)",
      nav_chat: "ವಹಿವಾಟು ಚಾಟ್ (Chat)",
      nav_growth_desk: "ಗ್ರೋತ್ ಡೆಸ್ಕ್ (Growth Desk)",
      nav_demo_gallery: "ಡೆಮೋ ಡೇಟಾಸೆಟ್‌ಗಳು (Demo Datasets)",
      workspace_note: "ಸಮ್ಮತಿ-ನಿಯಂತ್ರಿತ ಕಾರ್ಯಕ್ಷೇತ್ರ (Consent-controlled)",
      page_title_copilot: "AI ಮರ್ಚೆಂಟ್ ಗ್ರೋತ್ ಕೋಪೈಲಟ್",
      consent_heading: "ಮರ್ಚೆಂಟ್ ಡೇಟಾ ಸಮ್ಮತಿ (DPDP Consent)",
      upload_heading: "ಮರ್ಚೆಂಟ್ ವಹಿವಾಟು ಅಪ್‌ಲೋಡ್ (Upload)",
      payment_mix_heading: "ಪಾವತಿ ಮಿಶ್ರಣ ಮತ್ತು ಪೂರೈಕೆದಾರರ ಪಾಲು (Payment Mix)",
      opportunity_heading: "ವಾಣಿಜ್ಯ ಅವಕಾಶ ಆದ್ಯತೆ (Opportunity Priority)",
      mdr_heading: "MDR ಸನ್ನಿವೇಶ ಸಿಮ್ಯುಲೇಟರ್ (MDR Simulator)",
      weekly_heading: "ವಾರದ ವ್ಯಾಪಾರ ವಿಮರ್ಶೆ (Weekly Review)",
      analyze_btn: "ವಿಶ್ಲೇಷಣೆ ನಡೆಸಿ (Analyze)",
      load_demo_btn: "ಡೆಮೋ ಡೇಟಾ ಲೋಡ್ ಮಾಡಿ",
      export_pdf_btn: "ವಿಶ್ಲೇಷಣೆಯ PDF ಡೌನ್‌ಲೋಡ್ ಮಾಡಿ",
      simulate_mdr_btn: "MDR ಸಿಮ್ಯುಲೇಟ್ ಮಾಡಿ",
    },
  };

  function getTranslation(lang, key) {
    const pack = I18N_DICT[lang] || I18N_DICT.en;
    return pack[key] || I18N_DICT.en[key] || "";
  }

  function applyTranslations(doc, lang) {
    if (!doc || typeof doc.querySelectorAll !== "function") return;
    const safeLang = I18N_DICT[lang] ? lang : "en";
    doc.querySelectorAll("[data-i18n]").forEach((el) => {
      const key = el.dataset?.i18n;
      const text = key ? getTranslation(safeLang, key) : "";
      if (text) el.textContent = text;
    });
  }

  globalScope.PMI_I18N = {
    I18N_DICT,
    getTranslation,
    applyTranslations,
  };
})(typeof window !== "undefined" ? window : globalThis);
